#pragma once

#include <Arduino.h>

#include "app_config.h"
#include "utils/HoldButton.h"
#include "utils/ProvisioningRules.h"

class DeviceConfig;
class WifiService;
class WebServer;
class DNSServer;

// Staff dashboard and provisioning in a browser (issue #181): the Wi-Fi, the machine code with its MQTT password, and the broker.
// Opens a WPA2 access point "FreshVend-<machine code>" ("FreshVend-<board id>" before there is one) with this board's own password; the
// staff phone joins it and the captive page (or http://192.168.4.1) shows the form with two buttons:
//   Kiểm tra  only tries a login at the broker with the typed machine code and MQTT password (MQTT_TEST_TIMEOUT_MS) and says the result.
//             Uses the network the board is on; a board without network first joins the typed (or saved) Wi-Fi. Saves nothing.
//   Lưu       checks only the format, saves and reboots. It does not need a test before.
//
// Opens when, and what may be changed:
//   not provisioned, or no Wi-Fi known        at boot, and stays open   everything while not provisioned, else the Wi-Fi
//   Wi-Fi unreachable for 3 minutes           closes after 10 min idle  only the Wi-Fi: nobody is known to stand at the machine
//   BOOT (GPIO0) held 3 s, Serial WIFI_PORTAL closes after 10 min idle  everything
// BOOT held 10 s: factory reset. Never moves a servo; opens, tests and reboots only while the dispenser is IDLE or FAULT.
class WifiPortal
{
public:
    void begin(DeviceConfig &config, WifiService &wifi);
    // controllerSafe: dispenser IDLE or FAULT. staConnected: station Wi-Fi up.
    void loop(bool controllerSafe, bool staConnected);
    // Someone is at the machine (BOOT button, Serial): the whole form.
    void requestOpen() { openRequested = true; }
    // Forgets the Wi-Fi and the machine identity and reboots, as soon as no gate moves.
    void requestFactoryReset() { resetRequested = true; }

    // What the dashboard shows besides the settings: filled by main.cpp every loop (copy only, no work here).
    struct Status
    {
        const char *dispenserState = "";
        bool hasTemperature = false;
        float temperatureC = 0.0F;
        bool temperatureFault = false;
        bool mqttConnected = false;
        uint8_t queuedEvents = 0;
        bool bowlA = false;
        bool bowlB = false;
    };
    void setStatus(const Status &s) { status = s; }
    bool active() const { return running; }
    // The network is being tried with typed settings: the machine's own MQTT connection must wait.
    bool testing() const { return test == Test::WIFI || test == Test::CLOCK || test == Test::MQTT; }

private:
    enum class Test : uint8_t { NONE, WIFI, CLOCK, MQTT, PASSED, FAILED };

    void start(bool everything);
    void stop(const char *why);
    void handleRoot();
    void handleScan();
    void handleTest();
    void handleSave();
    void handleStatus();
    void handleApiStatus();
    void handleUseDefault();
    void handleRedirect();
    bool fromAccessPoint();
    void sendJson(int code, const char *json);
    void sendError(int code, const char *message);
    void stepTest();
    void enter(Test next);
    void finish(Test result, const char *message);
    // Reads the form into pending*; answers the request itself and returns false when it cannot be used.
    bool ready();
    bool readWifi();
    bool readIdentity();
    void forgetTyped();

    DeviceConfig *config = nullptr;
    WifiService *wifi = nullptr;
    WebServer *server = nullptr;
    DNSServer *dns = nullptr;
    Status status;
    HoldButton button{AppConfig::PORTAL_BUTTON_HOLD_MS, AppConfig::FACTORY_RESET_HOLD_MS};
    bool running = false;
    bool fullAccess = false;
    bool openRequested = false;
    bool resetRequested = false;
    bool autoOpened = false;
    unsigned long lastStaUpAt = 0;
    unsigned long lastRequestAt = 0;
    unsigned long testStartedAt = 0;
    unsigned long rebootAt = 0;

    Test test = Test::NONE;
    const char *testError = "";
    bool wifiWasUp = false;
    bool wifiChanged = false;
    bool identityChanged = false;
    char pendingSsid[33] = {};
    char pendingPassword[64] = {};
    ProvisioningRules::Identity pendingIdentity;
};
