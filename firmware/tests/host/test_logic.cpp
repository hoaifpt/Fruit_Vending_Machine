// Host tests for the pure firmware logic. Build and run: tests/host/run.sh   (needs only g++)
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>

// Arduino.h defines these; the headers under test must not use them as identifiers (they would not compile on the ESP32).
#define LOW 0x0
#define HIGH 0x1

#include "../../src/utils/BowlEventPolicy.h"
#include "../../src/utils/CommandJournal.h"
#include "../../src/utils/EventQueue.h"
#include "../../src/utils/HoldButton.h"
#include "../../src/utils/LogMask.h"
#include "../../src/utils/ProvisioningRules.h"
#include "../../src/utils/SwitchFilter.h"
#include "../../src/utils/TemperatureReporter.h"
#include "../../src/utils/WifiCredentialRules.h"

static int failures = 0;
#define CHECK(cond) do { if (!(cond)) { std::printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #cond); ++failures; } } while (0)

using Ev = SwitchFilter::Event;
using K = SwitchFilter::Kind;

static void switchTests()
{
    Ev e[SwitchFilter::MAX_EVENTS];
    // A bowl touches the lever for 40 ms: PRESS is confirmed 2 ms after contact, RELEASE carries the duration.
    {
        SwitchFilter f(5000, 2000, 10000000);
        f.reset(false, 0);
        CHECK(f.onEdge(true, 100000, e) == 0);
        CHECK(f.poll(true, 101000, e) == 0);          // 1 ms: not confirmed yet
        uint8_t n = f.poll(true, 102500, e);
        CHECK(n == 1 && e[0].kind == K::PRESS && e[0].atUs == 100000);
        n = f.onEdge(false, 140000, e);
        CHECK(n == 1 && e[0].kind == K::RELEASE && e[0].heldUs == 40000);
    }
    // Contact bounce (3 edges in 1 ms) is one press.
    {
        SwitchFilter f(5000, 2000, 10000000);
        f.reset(false, 0);
        f.onEdge(true, 100000, e);
        CHECK(f.onEdge(false, 100200, e) == 0);       // bounce inside the 5 ms window
        CHECK(f.onEdge(true, 100500, e) == 0);
        CHECK(f.poll(true, 103000, e) == 1 && e[0].kind == K::PRESS);
    }
    // A 300 us spike is a glitch: nothing is reported, the counter grows.
    {
        SwitchFilter f(5000, 2000, 10000000);
        f.reset(false, 0);
        f.onEdge(true, 100000, e);
        CHECK(f.onEdge(false, 100300, e) == 0);       // inside debounce window: ignored, poll resolves
        CHECK(f.poll(false, 106000, e) == 0);         // accepted release of an unconfirmed press
        CHECK(f.glitches() == 1 && !f.active());
    }
    // The loop was blocked (TLS handshake): both edges arrive late, the press is still reported with its real time.
    {
        SwitchFilter f(5000, 2000, 10000000);
        f.reset(false, 0);
        f.onEdge(true, 1000000, e);
        uint8_t n = f.onEdge(false, 1030000, e);
        CHECK(n == 2 && e[0].kind == K::PRESS && e[0].atUs == 1000000 && e[1].kind == K::RELEASE && e[1].heldUs == 30000);
    }
    // Stuck: reported once after the threshold.
    {
        SwitchFilter f(5000, 2000, 10000000);
        f.reset(false, 0);
        f.onEdge(true, 1000, e);
        f.poll(true, 4000, e);
        CHECK(f.poll(true, 9000000, e) == 0);
        uint8_t n = f.poll(true, 10001001, e);
        CHECK(n == 1 && e[0].kind == K::STUCK);
        CHECK(f.poll(true, 20000000, e) == 0);
    }
    // 32-bit microsecond wrap.
    {
        SwitchFilter f(5000, 2000, 10000000);
        f.reset(false, 0xFFFFF000u);
        f.onEdge(true, 0xFFFFF000u + 10000, e);       // wraps past 2^32
        uint8_t n = f.poll(true, 0xFFFFF000u + 13000, e);
        CHECK(n == 1 && e[0].kind == K::PRESS);
    }
    // Closed at boot: no PRESS, RELEASE is reported when it opens.
    {
        SwitchFilter f(5000, 2000, 10000000);
        f.reset(true, 0);
        CHECK(f.poll(true, 5000, e) == 0);
        uint8_t n = f.onEdge(false, 50000, e);
        CHECK(n == 1 && e[0].kind == K::RELEASE);
    }
}

static void temperatureTests()
{
    float out = 0;
    TemperatureReporter r(5, 1.0F, 60000, 15000, 3);
    // Warm-up: nothing before 3 samples; then the first value goes out at once.
    CHECK(!r.onSample(4.0F, 0, out));
    CHECK(!r.onSample(4.1F, 5000, out));
    CHECK(r.onSample(4.0F, 10000, out) && out == 4.0F);
    // Steady: one value per 60 s only.
    CHECK(!r.onSample(4.1F, 15000, out));
    CHECK(!r.onSample(4.2F, 55000, out));
    CHECK(r.onSample(4.1F, 70000, out));
    // One 20 degree spike (door, bad read) does not move the median.
    TemperatureReporter s(5, 1.0F, 60000, 15000, 3);
    s.onSample(4.0F, 0, out); s.onSample(4.0F, 5000, out); s.onSample(4.0F, 10000, out);
    CHECK(!s.onSample(24.0F, 25000, out));
    // A real rise (8 degrees held) is sent early, but not sooner than minGap after the last send.
    TemperatureReporter t(5, 1.0F, 60000, 15000, 3);
    t.onSample(4.0F, 0, out); t.onSample(4.0F, 5000, out); t.onSample(4.0F, 10000, out);
    bool early = false;
    for (int i = 0; i < 6; ++i) early |= t.onSample(12.0F, 15000 + i * 5000, out);
    CHECK(early && out >= 4.9F);
}

static void wifiTests()
{
    using R = WifiCredentialRules::Result;
    CHECK(WifiCredentialRules::check("Cafe", "12345678") == R::OK);
    CHECK(WifiCredentialRules::check("Cafe", "") == R::OK);
    CHECK(WifiCredentialRules::check("", "12345678") == R::SSID_EMPTY);
    CHECK(WifiCredentialRules::check("Cafe", "1234567") == R::PASSWORD_TOO_SHORT);
    CHECK(WifiCredentialRules::check("123456789012345678901234567890123", "12345678") == R::SSID_TOO_LONG);
    CHECK(WifiCredentialRules::check("a\nb", "12345678") == R::BAD_CHARACTER);
    char buf[32];
    CHECK(WifiCredentialRules::jsonEscape("a\"b\\c", buf, sizeof(buf)) && std::strcmp(buf, "a\\\"b\\\\c") == 0);
    CHECK(!WifiCredentialRules::jsonEscape("abcdefghijkl", buf, 5));
}

static void switchMoreTests()
{
    Ev e[SwitchFilter::MAX_EVENTS];
    // Default constructor values, reset clears state, accessors.
    SwitchFilter f;
    f.reset(false, 0);
    CHECK(!f.active() && !f.confirmed() && f.glitches() == 0);
    // Edge to the state already held, and an edge inside the bounce window that bounces back, are ignored.
    CHECK(f.onEdge(false, 100000, e) == 0);
    CHECK(f.onEdge(true, 200000, e) == 0);
    CHECK(f.onEdge(false, 200100, e) == 0);          // inside debounce: remembered as a late edge
    CHECK(f.onEdge(true, 200200, e) == 0);           // back to the held state: late edge forgotten
    CHECK(f.poll(true, 203000, e) == 1 && e[0].kind == K::PRESS);
    CHECK(f.confirmed() && f.active());
    // poll(): the bounce settled released; the real release time is the late edge, not the poll time.
    CHECK(f.onEdge(false, 300000, e) == 1 && e[0].kind == K::RELEASE);
    CHECK(f.onEdge(true, 310000, e) == 0);
    CHECK(f.onEdge(false, 310500, e) == 0);          // late edge at 310500
    uint8_t n = f.poll(false, 320000, e);            // settled released: glitch (held 0.5 ms < 2 ms)
    CHECK(n == 0 && !f.active() && f.glitches() == 1);
    // Stuck released after being reported: RELEASE comes with the full duration.
    SwitchFilter g(5000, 2000, 1000000);
    g.reset(false, 0);
    g.onEdge(true, 10000, e);
    g.poll(true, 13000, e);
    CHECK(g.poll(true, 1010001, e) == 1 && e[0].kind == K::STUCK && e[0].heldUs == 1000000);
    n = g.onEdge(false, 1500000, e);
    CHECK(n == 1 && e[0].kind == K::RELEASE && e[0].heldUs == 1490000);
    // After a release a new press starts clean (STUCK may be reported again).
    g.onEdge(true, 2000000, e);
    g.poll(true, 2003000, e);
    CHECK(g.poll(true, 3003001, e) == 1 && e[0].kind == K::STUCK);
}

static void temperatureMoreTests()
{
    float out = 0;
    // Window is clamped to 1..9 and an even sample count averages the two middle values.
    TemperatureReporter w0(0, 1.0F, 60000, 15000, 1);
    CHECK(w0.onSample(5.0F, 0, out) && out == 5.0F);
    TemperatureReporter big(50, 1.0F, 1000, 0, 4);
    float last = 0;
    for (int i = 0; i < 12; ++i) { float o; if (big.onSample(static_cast<float>(i % 4), i * 1000, o)) last = o; }
    CHECK(big.samples() == TemperatureReporter::MAX_WINDOW);
    CHECK(last >= 0.0F && last <= 3.0F);
    TemperatureReporter even(4, 1.0F, 60000, 0, 4);
    even.onSample(1.0F, 0, out); even.onSample(2.0F, 1, out); even.onSample(3.0F, 2, out);
    CHECK(even.onSample(4.0F, 3, out) && out == 2.5F);   // median of 1,2,3,4
    // Falling temperature also triggers an early report, and reset() starts over.
    TemperatureReporter t(3, 1.0F, 60000, 15000, 3);
    t.onSample(10.0F, 0, out); t.onSample(10.0F, 1000, out); CHECK(t.onSample(10.0F, 2000, out));
    bool early = false;
    for (int i = 0; i < 4; ++i) early |= t.onSample(5.0F, 20000 + i * 5000, out);
    CHECK(early && out == 5.0F);
    t.reset();
    CHECK(t.samples() == 0 && !t.onSample(5.0F, 100000, out));
    // Time wrap-around of millis().
    TemperatureReporter wrap(1, 1.0F, 60000, 15000, 1);
    CHECK(wrap.onSample(4.0F, 0xFFFFFF00u, out));
    CHECK(!wrap.onSample(4.0F, 0xFFFFFF00u + 30000u, out));
    CHECK(wrap.onSample(4.0F, 0xFFFFFF00u + 60000u, out));
}

static void wifiMoreTests()
{
    using R = WifiCredentialRules::Result;
    CHECK(WifiCredentialRules::check(nullptr, "12345678") == R::SSID_EMPTY);
    CHECK(WifiCredentialRules::check("Cafe", nullptr) == R::OK);
    std::string longPass(64, 'x');
    CHECK(WifiCredentialRules::check("Cafe", longPass.c_str()) == R::PASSWORD_TOO_LONG);
    CHECK(WifiCredentialRules::check("Cafe", "1234567\x7f") == R::BAD_CHARACTER);
    CHECK(WifiCredentialRules::check("Ca\x7f", "12345678") == R::BAD_CHARACTER);
    CHECK(WifiCredentialRules::check("Cafe", "1234\n5678") == R::BAD_CHARACTER);
    CHECK(WifiCredentialRules::check("Quán cà phê", "mật-khẩu-123") == R::OK); // UTF-8 bytes >= 0x80 are allowed
    // Fingerprint: stable, sensitive to both fields and to the field boundary, null-safe.
    const uint32_t f1 = WifiCredentialRules::fingerprint("Cafe", "12345678");
    CHECK(f1 == WifiCredentialRules::fingerprint("Cafe", "12345678"));
    CHECK(f1 != WifiCredentialRules::fingerprint("Cafe", "12345679"));
    CHECK(f1 != WifiCredentialRules::fingerprint("Cafe2", "12345678"));
    CHECK(WifiCredentialRules::fingerprint("ab", "c") != WifiCredentialRules::fingerprint("a", "bc"));
    CHECK(WifiCredentialRules::fingerprint(nullptr, nullptr) == WifiCredentialRules::fingerprint("", ""));
    char buf[16];
    CHECK(WifiCredentialRules::jsonEscape(nullptr, buf, sizeof(buf)) && buf[0] == '\0');
    CHECK(WifiCredentialRules::jsonEscape("a\tb", buf, sizeof(buf)) && std::strcmp(buf, "a\\u0009b") == 0);
    CHECK(!WifiCredentialRules::jsonEscape("\t\t\t", buf, 8));      // escape does not fit
    CHECK(!WifiCredentialRules::jsonEscape("\"\"", buf, 3));         // two-byte escape does not fit
    CHECK(!WifiCredentialRules::jsonEscape("abcd", buf, 4));         // no room for the terminator
    CHECK(!WifiCredentialRules::jsonEscape("", buf, 0));
}

using Queue = EventQueue<4, 24, 32>;

static void queueTests()
{
    Queue q;
    CHECK(q.empty() && !q.full() && q.size() == 0 && !q.hasDropped());
    q.popFront(); // no-op on an empty queue
    CHECK(q.push(nullptr, "{}") == Queue::Result::REJECTED_INVALID);
    CHECK(q.push("X", nullptr) == Queue::Result::REJECTED_INVALID);
    CHECK(q.push("", "{}") == Queue::Result::REJECTED_INVALID);
    CHECK(q.push("A_VERY_LONG_EVENT_TYPE_NAME_X", "{}") == Queue::Result::REJECTED_TOO_LARGE);
    CHECK(q.push("X", "{\"too\":\"long-details-beyond-thirty-two-bytes\"}") == Queue::Result::REJECTED_TOO_LARGE);
    CHECK(Queue::priorityOf(nullptr) == Queue::Priority::IMPORTANT);
    CHECK(Queue::priorityOf("BOWL_SENSOR_TRIGGERED") == Queue::Priority::CONTACT);
    CHECK(Queue::priorityOf("LIMIT_SWITCH_TRIGGERED") == Queue::Priority::CONTACT);
    CHECK(Queue::priorityOf("FAULT") == Queue::Priority::IMPORTANT);

    // FIFO order is kept, wrap-around of the ring works.
    for (int round = 0; round < 3; ++round)
    {
        CHECK(q.push("DISPENSE_ACCEPTED", "{\"n\":1}") == Queue::Result::QUEUED);
        CHECK(q.push("DISPENSE_COMPLETED", "{\"n\":2}") == Queue::Result::QUEUED);
        CHECK(std::strcmp(q.front().eventType, "DISPENSE_ACCEPTED") == 0);
        q.popFront();
        CHECK(std::strcmp(q.front().eventType, "DISPENSE_COMPLETED") == 0);
        q.popFront();
    }
    CHECK(q.empty());

    // Full of LOW events: a new LOW evicts the oldest LOW, order of the rest is kept, the loss is counted.
    for (int i = 0; i < 4; ++i)
    {
        char d[16]; std::snprintf(d, sizeof(d), "{\"i\":%d}", i);
        CHECK(q.push("BOWL_SENSOR_TRIGGERED", d) == Queue::Result::QUEUED);
    }
    CHECK(q.full());
    CHECK(q.push("BOWL_SENSOR_TRIGGERED", "{\"i\":4}") == Queue::Result::QUEUED_EVICTED_OLDER);
    CHECK(q.droppedLow() == 1 && q.droppedHigh() == 0 && q.hasDropped());
    CHECK(std::strcmp(q.front().details, "{\"i\":1}") == 0);
    // A HIGH event also evicts the oldest LOW.
    CHECK(q.push("FAULT", "{}") == Queue::Result::QUEUED_EVICTED_OLDER);
    CHECK(q.droppedLow() == 2);
    q.clearDropped();
    CHECK(!q.hasDropped());
    while (!q.empty()) q.popFront();

    // Full of HIGH events: nothing important is overwritten; the newest is the one lost (LOW or HIGH), counted per class.
    for (int i = 0; i < 4; ++i) CHECK(q.push("DISPENSE_COMPLETED", "{}") == Queue::Result::QUEUED);
    CHECK(q.push("BOWL_SENSOR_TRIGGERED", "{}") == Queue::Result::DROPPED_FULL);
    CHECK(q.push("FAULT", "{}") == Queue::Result::DROPPED_FULL);
    CHECK(q.droppedLow() == 1 && q.droppedHigh() == 1 && q.size() == 4);
    // Mixed: eviction takes the oldest LOW in the middle of the queue.
    Queue m;
    m.push("FAULT", "{\"k\":0}");
    m.push("BOWL_SENSOR_TRIGGERED", "{\"k\":1}");
    m.push("FAULT_CLEARED", "{\"k\":2}");
    m.push("BOWL_SENSOR_TRIGGERED", "{\"k\":3}");
    CHECK(m.push("DISPENSE_ABORTED", "{\"k\":4}") == Queue::Result::QUEUED_EVICTED_OLDER);
    const char *expect[] = {"{\"k\":0}", "{\"k\":2}", "{\"k\":3}", "{\"k\":4}"};
    for (const char *x : expect) { CHECK(std::strcmp(m.front().details, x) == 0); m.popFront(); }
}

static void bowlPolicyTests()
{
    using P = BowlEventPolicy;
    // During a dispense every press counts and is sent, never limited.
    P p(5000, 60000, 3000);
    for (uint32_t t = 0; t < 5; ++t)
    {
        P::Decision d = p.onPress(0, true, false, 1000 + t * 10);
        CHECK(d.countForCycle && d.publish && d.suppressed == 0 && !d.raiseUnexpected);
    }
    // Idle burst: first goes out and raises the fault, the next ones inside 5 s are counted, then reported as `suppressed`.
    P q(5000, 60000, 3000);
    P::Decision d = q.onPress(1, false, true, 100000);
    CHECK(!d.countForCycle && d.publish && d.suppressed == 0 && d.raiseUnexpected);
    for (int i = 1; i <= 3; ++i)
    {
        d = q.onPress(1, false, true, 100000 + i * 100);
        CHECK(!d.publish && !d.raiseUnexpected);
    }
    d = q.onPress(1, false, true, 105001);
    CHECK(d.publish && d.suppressed == 3 && !d.raiseUnexpected);     // fault limited to once per 60 s
    d = q.onPress(1, false, true, 160001);
    CHECK(d.publish && d.suppressed == 0 && d.raiseUnexpected);
    // Columns are independent; out-of-range column is treated as B.
    CHECK(q.onPress(0, false, true, 100500).publish);
    CHECK(!q.onPress(9, false, true, 160002).publish);
    // Right after a dispense the falling/taken bowl is not "unexpected"; not idle (maintenance) never is.
    P r(5000, 60000, 3000);
    r.noteCycleEnd(10000);
    CHECK(!r.onPress(0, false, true, 11000).raiseUnexpected);
    CHECK(r.onPress(0, false, true, 13000).raiseUnexpected == true);
    CHECK(!r.onPress(1, false, false, 20000).raiseUnexpected);
    // A press during a dispense carries over pending suppressed counts.
    P s(5000, 60000, 3000);
    s.onPress(0, false, false, 0);
    s.onPress(0, false, false, 10);
    s.onPress(0, false, false, 20);
    d = s.onPress(0, true, false, 30);
    CHECK(d.countForCycle && d.suppressed == 2);
    // millis() wrap.
    P w(5000, 60000, 3000);
    w.onPress(0, false, true, 0xFFFFFF00u);
    CHECK(!w.onPress(0, false, true, 0xFFFFFF00u + 1000u).publish);
    CHECK(w.onPress(0, false, true, 0xFFFFFF00u + 6000u).publish);
}

// ---- issue #181: field provisioning

static uint32_t fakeRandomNext = 0;
static uint32_t fakeRandom() { return fakeRandomNext++; }

static void provisioningTests()
{
    using namespace ProvisioningRules;
    char code[CODE_MAX + 1];
    CHECK(normalizeCode("  fv-02 ", code) && std::strcmp(code, "FV-02") == 0);
    CHECK(!normalizeCode("", code) && !normalizeCode("   ", code) && !normalizeCode("FV 02", code) && !normalizeCode("FV/#", code) && code[0] == 0);
    CHECK(normalizeCode(std::string(64, 'A').c_str(), code) && !normalizeCode(std::string(65, 'A').c_str(), code));
    CHECK(validMqttPassword("1") && validMqttPassword("123123") && validMqttPassword(std::string(64, 'x').c_str()));
    CHECK(!validMqttPassword("") && !validMqttPassword(std::string(65, 'x').c_str()) && !validMqttPassword("1234\n5678") && !validMqttPassword("1234567\x7f"));
    CHECK(validHost("mqtt.example.com") && validHost("192.168.1.5"));
    CHECK(!validHost("") && !validHost(".a") && !validHost("-a") && !validHost("a b") && !validHost("a/b") && !validHost(std::string(65, 'a').c_str()));
    CHECK(ipLiteral("192.168.1.5") && !ipLiteral("mqtt.a1") && !ipLiteral("..."));
    uint16_t port = 7;
    CHECK(parsePort("1883", port) && port == 1883 && parsePort("65535", port) && port == 65535);
    CHECK(!parsePort("", port) && !parsePort("0", port) && !parsePort("65536", port) && !parsePort("123456", port) && !parsePort("18a", port) && port == 65535);

    // A fresh production board: only the broker is known.
    Identity fresh;
    std::strcpy(fresh.host, "mqtt.example.com");
    CHECK(!fresh.provisioned());
    Identity out;
    bool changed = false;
    Form form;
    CHECK(resolve(fresh, true, form, out, changed) == Result::CODE_EMPTY);
    form.machineCode = "fv 02";
    CHECK(resolve(fresh, true, form, out, changed) == Result::CODE_INVALID);
    form.machineCode = "fv-02";
    CHECK(resolve(fresh, true, form, out, changed) == Result::PASSWORD_EMPTY);
    // A short password is accepted: the broker decides. Only an unusable one is refused.
    form.mqttPassword = "123123";
    CHECK(resolve(fresh, true, form, out, changed) == Result::OK && std::strcmp(out.mqttPassword, "123123") == 0);
    form.mqttPassword = "12\n";
    CHECK(resolve(fresh, true, form, out, changed) == Result::PASSWORD_INVALID);
    form.mqttPassword = "secret-02";
    CHECK(resolve(fresh, true, form, out, changed) == Result::OK && changed && out.provisioned());
    CHECK(std::strcmp(out.machineCode, "FV-02") == 0 && std::strcmp(out.host, "mqtt.example.com") == 0 && out.port == 8883 && out.tls);
    // Also when it opened by itself: an unprovisioned board has nothing to protect.
    CHECK(resolve(fresh, false, form, out, changed) == Result::OK);
    Identity noBroker;
    CHECK(resolve(noBroker, true, form, out, changed) == Result::HOST_EMPTY);
    form.host = "192.168.1.5";
    CHECK(resolve(fresh, true, form, out, changed) == Result::TLS_NEEDS_NAME);
    form.tls = "0";
    form.port = "0";
    CHECK(resolve(fresh, true, form, out, changed) == Result::PORT_INVALID);
    form.port = "1883";
    CHECK(resolve(fresh, true, form, out, changed) == Result::OK && !out.tls && out.port == 1883);
    form.host = "bad host";
    CHECK(resolve(fresh, true, form, out, changed) == Result::HOST_INVALID);

    // A provisioned machine.
    Identity running;
    std::strcpy(running.machineCode, "FV-02");
    std::strcpy(running.mqttPassword, "secret-02");
    std::strcpy(running.host, "mqtt.example.com");
    Form keep; // Wi-Fi only: every identity field left empty
    CHECK(resolve(running, false, keep, out, changed) == Result::OK && !changed && std::strcmp(out.mqttPassword, "secret-02") == 0);
    keep.machineCode = "FV-02"; // the page sends the fields it shows
    keep.host = "mqtt.example.com";
    keep.port = "8883";
    keep.tls = "1";
    CHECK(resolve(running, false, keep, out, changed) == Result::OK && !changed);
    // Wi-Fi lost: the identity is read-only.
    Form move;
    move.machineCode = "FV-03";
    move.mqttPassword = "secret-03";
    CHECK(resolve(running, false, move, out, changed) == Result::READ_ONLY);
    Form renew;
    renew.mqttPassword = "secret-new";
    CHECK(resolve(running, false, renew, out, changed) == Result::READ_ONLY);
    // Opened on site: everything may change; another code or broker comes with its own password, never with the saved one.
    CHECK(resolve(running, true, renew, out, changed) == Result::OK && changed);
    CHECK(resolve(running, true, move, out, changed) == Result::OK && changed && std::strcmp(out.machineCode, "FV-03") == 0 && std::strcmp(out.mqttPassword, "secret-03") == 0);
    move.mqttPassword = "";
    CHECK(resolve(running, true, move, out, changed) == Result::PASSWORD_NEEDED);
    Form broker;
    broker.host = "evil.example.com";
    CHECK(resolve(running, true, broker, out, changed) == Result::PASSWORD_NEEDED);
    Form brokerPort;
    brokerPort.port = "1883";
    CHECK(resolve(running, true, brokerPort, out, changed) == Result::PASSWORD_NEEDED);
    Form plain;
    plain.tls = "0";
    CHECK(resolve(running, true, plain, out, changed) == Result::PASSWORD_NEEDED);

    char name[SSID_MAX + 1];
    accessPointName("", "A1B2C3", name);
    CHECK(std::strcmp(name, "FreshVend-A1B2C3") == 0);
    accessPointName("FV-02", "A1B2C3", name);
    CHECK(std::strcmp(name, "FreshVend-FV-02") == 0);
    accessPointName(std::string(64, 'Z').c_str(), "A1B2C3", name);
    CHECK(std::strlen(name) == 32);

    // Over all 256 byte values each of the 31 characters comes 8 times: bytes 248..255 are drawn again.
    int seen[256] = {};
    char pass[PORTAL_PASSWORD_LENGTH + 1];
    fakeRandomNext = 0;
    std::string all;
    while (all.size() < 240) { makePortalPassword(fakeRandom, pass); CHECK(std::strlen(pass) == 10); all += pass; }
    for (char c : all) { ++seen[static_cast<unsigned char>(c)]; CHECK(std::strchr("23456789abcdefghjkmnpqrstuvwxyz", c) != nullptr); }
    CHECK(seen['2'] == 8 && seen['0'] == 0 && seen['o'] == 0 && seen['1'] == 0 && seen['l'] == 0 && seen['i'] == 0);
    fakeRandomNext = 248;
    makePortalPassword(fakeRandom, pass);
    CHECK(std::strcmp(pass, "23456789ab") == 0);
}

static void holdButtonTests()
{
    using E = HoldButton::Event;
    HoldButton b(3000, 10000);
    CHECK(b.update(false, 0) == E::NONE && b.update(true, 100) == E::NONE);
    CHECK(b.update(true, 3099) == E::NONE && b.update(true, 3100) == E::SHORT_HOLD && b.update(true, 5000) == E::NONE);
    CHECK(b.update(true, 10099) == E::NONE && b.update(true, 10100) == E::LONG_HOLD && b.update(true, 60000) == E::NONE);
    // Released and pressed again: starts over. A tap does nothing.
    CHECK(b.update(false, 60001) == E::NONE && b.update(true, 60002) == E::NONE && b.update(true, 61000) == E::NONE && b.update(false, 61001) == E::NONE);
    CHECK(b.update(true, 70000) == E::NONE && b.update(true, 73000) == E::SHORT_HOLD);
    // loop() blocked past both times: only the long one. millis() wraps.
    HoldButton w(3000, 10000);
    CHECK(w.update(true, 0xFFFFFF00u) == E::NONE && w.update(true, 0xFFFFFF00u + 12000u) == E::LONG_HOLD && w.update(true, 20000) == E::NONE);
}

static std::string masked(const char *text)
{
    char line[160];
    std::snprintf(line, sizeof(line), "%s", text);
    LogMask::maskPasswords(line);
    return line;
}

static void logMaskTests()
{
    CHECK(masked("Machine FV-01 online") == "Machine FV-01 online");
    CHECK(masked("password=hunter22") == "password=***");
    CHECK(masked("mqttPassword: abc def, host x") == "mqttPassword: ***, host x");
    CHECK(masked("{\"password\":\"a,b\",\"n\":1}") == "{\"password\":\"***\",\"n\":1}");
    CHECK(masked("{\"password\":\"a\\\"b\",\"n\":1}") == "{\"password\":\"***\",\"n\":1}");
    CHECK(masked("PASSWORD=ab") == "PASSWORD=**");
    CHECK(masked("FV_WIFI_PASSWORD=x, FV_MQTT_PASSWORD=yyyy") == "FV_WIFI_PASSWORD=*, FV_MQTT_PASSWORD=***");
    CHECK(masked("Wi-Fi 'Cafe', password=set") == "Wi-Fi 'Cafe', password=set");
    CHECK(masked("password=missing") == "password=missing" && masked("password=") == "password=");
    CHECK(masked("the password is wrong") == "the password is wrong");
}

static void journalTests()
{
    using J = CommandJournal;
    J j;
    CHECK(j.find("D-1", 'A') == nullptr && !j.anyGateOpen());
    j.begin("D-1", 'A');
    CHECK(j.find("D-1", 'A')->state == J::State::RUNNING);
    CHECK(j.find("D-1", 'B') == nullptr && j.find("D-1", 'A', "OPEN_LOWER") == nullptr && j.find("D-1", 'A')->gate == 0);

    // Reboot in the middle of the cycle: the stored copy says ABORTED, once.
    J after;
    CHECK(after.restore(&j.data(), sizeof(J::Data)));
    J::Record r;
    CHECK(after.takeInterrupted(r));
    CHECK(std::strcmp(r.commandId, "D-1") == 0 && std::strcmp(r.reason, "INTERRUPTED_BY_REBOOT") == 0);
    CHECK(!after.takeInterrupted(r));
    CHECK(after.find("D-1", 'A')->state == J::State::DONE_ABORTED);

    // A finished command keeps its answer; a forgotten one can run.
    CHECK(j.finish("D-1", 'A', "", true, "", 1));
    CHECK(j.find("D-1", 'A')->state == J::State::DONE_OK && j.find("D-1", 'A')->bowlCount == 1);
    CHECK(!j.finish("nope", 'A', "", true, "", 1));
    // Issue #174: a gate command keeps its servo.
    j.begin("MC-1-1", 'B', "OPEN_LOWER", 'U');
    CHECK(j.find("MC-1-1", 'B', "OPEN_LOWER")->gate == 'U');
    j.forget("MC-1-1", 'B', "OPEN_LOWER");
    CHECK(j.find("MC-1-1", 'B', "OPEN_LOWER") == nullptr);

    // Gates are independent and survive a restore.
    j.setGate('A', false, true);
    j.setGate('B', true, true);
    J gates;
    CHECK(gates.restore(&j.data(), sizeof(J::Data)));
    CHECK(gates.gateOpen('A', false) && gates.gateOpen('B', true) && !gates.gateOpen('A', true) && !gates.gateOpen('B', false));
    const uint8_t saved = gates.openGates();
    gates.setGate('A', false, false);
    gates.setGate('B', true, false);
    CHECK(!gates.anyGateOpen());
    gates.setOpenGates(saved);
    CHECK(gates.gateOpen('A', false) && gates.gateOpen('B', true));
    gates.setOpenGates(0);

    // The oldest of more than CAPACITY commands is the one forgotten.
    J full;
    char id[16];
    for (unsigned i = 0; i <= J::CAPACITY; ++i)
    {
        std::snprintf(id, sizeof(id), "D-%u", i);
        full.begin(id, 'A');
        full.finish(id, 'A', "", true, "", 1);
    }
    CHECK(full.find("D-0", 'A') == nullptr && full.find("D-1", 'A') != nullptr && full.find(id, 'A') != nullptr);

    // Garbage or another format is refused.
    J bad;
    J::Data other = j.data();
    other.format = 99;
    CHECK(!bad.restore(&other, sizeof(other)) && !bad.restore(&other, 3) && !bad.restore(nullptr, 0));
    CHECK(!bad.anyGateOpen());
}

int main()
{
    journalTests();
    switchTests();
    temperatureTests();
    wifiTests();
    switchMoreTests();
    temperatureMoreTests();
    wifiMoreTests();
    queueTests();
    bowlPolicyTests();
    provisioningTests();
    holdButtonTests();
    logMaskTests();
    if (failures == 0) std::printf("all host tests passed\n");
    return failures == 0 ? 0 : 1;
}
