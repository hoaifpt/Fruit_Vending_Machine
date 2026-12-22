#include "WifiPortal.h"

#include <DNSServer.h>
#include <WebServer.h>
#include <WiFi.h>
#include <esp_system.h>

#include "app_config.h"
#include "pin_config.h"
#include "services/DeviceConfig.h"
#include "services/WifiService.h"
#include "utils/Logger.h"
#include "utils/WifiCredentialRules.h"

namespace
{
    constexpr uint8_t DNS_PORT = 53;

    // Vietnamese mobile page: dashboard (polls /api/status) + Wi-Fi form. Text from the device is always put in with textContent.
    const char PAGE[] PROGMEM = R"HTML(<!doctype html><html lang="vi"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>FreshVend - Máy bán hàng</title>
<style>body{font-family:system-ui,sans-serif;margin:0;background:#f3f6f4;color:#14231a}main{max-width:520px;margin:0 auto;padding:14px}
h1{font-size:1.25rem;margin:4px 0 10px}h2{font-size:1rem;margin:0 0 8px}.card{background:#fff;border-radius:12px;padding:14px;box-shadow:0 1px 4px #0002;margin-bottom:12px}
.grid{display:grid;grid-template-columns:1fr 1fr;gap:8px}.k{background:#eef3ef;border-radius:8px;padding:8px}.k b{display:block;font-size:.75rem;color:#566;font-weight:600}
.k span{font-size:1.05rem;font-weight:700;word-break:break-word}.ok{color:#1a7f45}.bad{color:#b3261e}.warn{color:#a86400}
label{display:block;margin:10px 0 4px;font-weight:600}select,input,button{width:100%;box-sizing:border-box;font-size:1rem;padding:10px;border-radius:8px;border:1px solid #9ab}
button{background:#1a7f45;color:#fff;border:0;margin-top:12px;font-weight:600}button.alt{background:#456}button:disabled{background:#889}
#msg{margin-top:12px;font-weight:600}small{color:#566}</style></head><body><main>
<h1 id="title">FreshVend</h1>
<div class="card"><h2>Trạng thái máy</h2><div class="grid">
<div class="k"><b>Wi-Fi</b><span id="wifi">...</span></div><div class="k"><b>Máy chủ (MQTT)</b><span id="mqtt">...</span></div>
<div class="k"><b>Trạng thái xuất hàng</b><span id="state">...</span></div><div class="k"><b>Nhiệt độ</b><span id="temp">...</span></div>
<div class="k"><b>Công tắc bát A / B</b><span id="bowl">...</span></div><div class="k"><b>Sự kiện chờ gửi</b><span id="queue">...</span></div>
<div class="k"><b>Địa chỉ IP / tín hiệu</b><span id="ip">...</span></div><div class="k"><b>Hoạt động / bộ nhớ trống</b><span id="up">...</span></div>
</div><small id="src"></small></div>
<div class="card"><h2>Cài đặt Wi-Fi</h2>
<label for="ssid">Mạng Wi-Fi</label><select id="ssid"><option value="">Đang quét...</option></select>
<input id="manual" placeholder="Hoặc nhập tên Wi-Fi (SSID) thủ công" maxlength="32" style="margin-top:6px">
<label for="pw">Mật khẩu Wi-Fi</label><input id="pw" type="password" maxlength="63" autocomplete="off" placeholder="Để trống nếu Wi-Fi không có mật khẩu">
<button id="rescan" class="alt" type="button">Quét lại</button>
<button id="go" type="button">Kết nối &amp; lưu</button>
<button id="def" class="alt" type="button" style="display:none">Dùng lại Wi-Fi mặc định (.env)</button><div id="msg"></div>
<p><small>Chỉ hỗ trợ Wi-Fi 2.4 GHz. Máy chỉ lưu cấu hình sau khi kết nối thử thành công, rồi tự khởi động lại và kết nối máy chủ.</small></p></div>
</main><script>
const $=id=>document.getElementById(id);let busy=false;
function say(t,c){const m=$('msg');m.textContent=t;m.className=c||''}
function set(id,t,c){const e=$(id);e.textContent=t;e.className=c||''}
async function status(){try{const j=await (await fetch('/api/status')).json();
 $('title').textContent='FreshVend · '+j.machine+' · fw '+j.fw;
 set('wifi',j.wifi.connected?('Đã kết nối: '+j.wifi.ssid):(j.wifi.ssid?('Chưa kết nối: '+j.wifi.ssid):'Chưa cấu hình'),j.wifi.connected?'ok':'bad');
 set('mqtt',j.mqtt.connected?'Đã kết nối':(j.mqtt.configured?'Mất kết nối':'Chưa cấu hình'),j.mqtt.connected?'ok':'bad');
 set('state',j.state,j.state==='FAULT'?'bad':'');
 set('temp',j.temp.fault?'Lỗi cảm biến':(j.temp.value===null?'Đang đọc...':j.temp.value.toFixed(1)+' °C'),j.temp.fault?'bad':'');
 set('bowl',(j.bowl.a?'ĐANG CHẠM':'nghỉ')+' / '+(j.bowl.b?'ĐANG CHẠM':'nghỉ'),(j.bowl.a||j.bowl.b)?'warn':'');
 set('queue',String(j.queued),j.queued>0?'warn':'');
 set('ip',j.wifi.connected?(j.wifi.ip+' · '+j.wifi.rssi+' dBm'):'-');
 set('up',Math.floor(j.uptimeS/60)+' phút · '+Math.round(j.freeHeap/1024)+' KB');
 const s={portal:'Wi-Fi hiện tại do nhân viên cài qua trình duyệt.',env:'Wi-Fi hiện tại lấy từ cấu hình lúc nạp firmware (.env).',none:'Chưa có Wi-Fi nào được cấu hình.'};
 $('src').textContent=(s[j.wifi.source]||'')+(j.wifi.supersededByEnv?' (Wi-Fi cũ đã bị thay vì .env mới.)':'');
 $('def').style.display=(j.wifi.source==='portal'&&j.wifi.envAvailable)?'block':'none';
}catch(e){}}
async function scan(){$('ssid').innerHTML='<option value="">Đang quét...</option>';
 try{for(let i=0;i<12;i++){const j=await (await fetch('/scan')).json();
  if(j.scanning){await new Promise(s=>setTimeout(s,1000));continue}
  const s=$('ssid');s.innerHTML='<option value="">-- chọn Wi-Fi --</option>';
  j.networks.forEach(n=>{const o=document.createElement('option');o.value=n.ssid;o.textContent=n.ssid+(n.open?' (mở)':'')+'  '+n.rssi+' dBm';s.appendChild(o)});return}
 }catch(e){}$('ssid').innerHTML='<option value="">Không quét được, hãy nhập tay</option>'}
async function poll(){for(let i=0;i<40;i++){await new Promise(s=>setTimeout(s,1000));
 try{const j=await (await fetch('/status')).json();
  if(j.state==='ok'){say('Đã kết nối và lưu. Máy đang khởi động lại và kết nối máy chủ, vài giây nữa sẽ hoạt động.','ok');return}
  if(j.state==='failed'){say('Không kết nối được. Kiểm tra tên/mật khẩu Wi-Fi (chỉ 2.4 GHz) rồi thử lại. Chưa lưu gì.','bad');busy=false;$('go').disabled=false;return}
 }catch(e){}}
 say('Mất kết nối với máy, nếu đã khởi động lại thì cấu hình đã được lưu.','')}
$('go').onclick=async()=>{if(busy)return;const ssid=$('manual').value.trim()||$('ssid').value;
 if(!ssid){say('Hãy chọn hoặc nhập tên Wi-Fi.','bad');return}
 busy=true;$('go').disabled=true;say('Đang kết nối thử...','');
 const body=new URLSearchParams({ssid:ssid,pass:$('pw').value});
 try{const r=await fetch('/save',{method:'POST',body:body});const j=await r.json();
  if(!r.ok){say(j.error||'Lỗi','bad');busy=false;$('go').disabled=false;return}poll()}
 catch(e){say('Lỗi mạng, thử lại.','bad');busy=false;$('go').disabled=false}};
$('def').onclick=async()=>{if(!confirm('Quay lại Wi-Fi mặc định trong firmware? Máy sẽ khởi động lại.'))return;
 try{await fetch('/use-default',{method:'POST'});say('Đang khởi động lại với Wi-Fi mặc định...','ok')}catch(e){say('Lỗi mạng, thử lại.','bad')}};
$('rescan').onclick=scan;scan();status();setInterval(status,3000);
</script></body></html>)HTML";
}

void WifiPortal::begin(DeviceConfig &cfg, WifiService &wifiService)
{
    config = &cfg;
    wifi = &wifiService;
    bootAt = millis();
    lastStaUpAt = bootAt;
    if (!AppConfig::PORTAL_ENABLED)
    {
        Logger::info("Wi-Fi portal disabled: set FV_PORTAL_PASSWORD (8..63 characters) in firmware/.env to enable it");
        return;
    }
    pinMode(PinConfig::BOOT_BUTTON, INPUT_PULLUP);
    snprintf(apName, sizeof(apName), "FreshVend-%s", config->machineCode());
}

void WifiPortal::sendJson(int code, const char *json)
{
    server->sendHeader("Cache-Control", "no-store");
    server->send(code, "application/json", json);
}

void WifiPortal::start()
{
    if (running)
    {
        return;
    }
    wifi->pause(true);
    WiFi.mode(WIFI_AP_STA);
    if (!WiFi.softAP(apName, AppConfig::PORTAL_PASSWORD, 1, 0, 2))
    {
        Logger::error("WIFI_PORTAL", "Could not start the access point");
        WiFi.mode(WIFI_STA);
        wifi->pause(false);
        return;
    }
    dns = new DNSServer();
    dns->start(DNS_PORT, "*", WiFi.softAPIP());
    server = new WebServer(80);
    server->on("/", HTTP_GET, [this]() { handleRoot(); });
    server->on("/scan", HTTP_GET, [this]() { handleScan(); });
    server->on("/save", HTTP_POST, [this]() { handleSave(); });
    server->on("/status", HTTP_GET, [this]() { handleStatus(); });
    server->on("/api/status", HTTP_GET, [this]() { handleApiStatus(); });
    server->on("/use-default", HTTP_POST, [this]() { handleUseDefault(); });
    server->onNotFound([this]() { handleRedirect(); }); // captive-portal probes (generate_204, hotspot-detect, ...)
    server->begin();
    WiFi.scanNetworks(true);
    running = true;
    test = Test::NONE;
    lastRequestAt = millis();
    Logger::info("Wi-Fi portal open: join '%s' then browse to http://%s", apName, WiFi.softAPIP().toString().c_str());
}

void WifiPortal::stop(const char *why)
{
    if (!running)
    {
        return;
    }
    Logger::info("Wi-Fi portal closed (%s)", why);
    server->stop();
    dns->stop();
    delete server;
    delete dns;
    server = nullptr;
    dns = nullptr;
    WiFi.softAPdisconnect(true);
    WiFi.mode(WIFI_STA);
    running = false;
    test = Test::NONE;
    pendingPassword[0] = '\0';
    wifi->pause(false);
}

void WifiPortal::handleRoot()
{
    lastRequestAt = millis();
    server->sendHeader("Cache-Control", "no-store");
    server->send_P(200, "text/html; charset=utf-8", PAGE);
}

void WifiPortal::handleRedirect()
{
    lastRequestAt = millis();
    server->sendHeader("Location", String("http://") + WiFi.softAPIP().toString() + "/", true);
    server->send(302, "text/plain", "");
}

void WifiPortal::handleScan()
{
    lastRequestAt = millis();
    const int n = WiFi.scanComplete();
    if (n == WIFI_SCAN_RUNNING)
    {
        sendJson(200, "{\"scanning\":true}");
        return;
    }
    if (n < 0)
    {
        WiFi.scanNetworks(true);
        sendJson(200, "{\"scanning\":true}");
        return;
    }
    String out;
    out.reserve(1400);
    out += "{\"scanning\":false,\"machine\":\"";
    out += config->machineCode();
    out += "\",\"networks\":[";
    bool first = true;
    int added = 0;
    for (int i = 0; i < n && added < 20; ++i)
    {
        const String name = WiFi.SSID(i);
        if (name.length() == 0 || name.length() > 32)
        {
            continue;
        }
        char escaped[100];
        if (!WifiCredentialRules::jsonEscape(name.c_str(), escaped, sizeof(escaped)))
        {
            continue;
        }
        if (!first)
        {
            out += ',';
        }
        first = false;
        out += "{\"ssid\":\"";
        out += escaped;
        out += "\",\"rssi\":";
        out += WiFi.RSSI(i);
        out += ",\"open\":";
        out += WiFi.encryptionType(i) == WIFI_AUTH_OPEN ? "true" : "false";
        out += '}';
        ++added;
    }
    out += "]}";
    WiFi.scanDelete();
    sendJson(200, out.c_str());
}

void WifiPortal::handleSave()
{
    // Changes only from the password-protected access point, not from the store network the machine may still be joined to.
    if (server->client().localIP() != WiFi.softAPIP())
    {
        sendJson(403, "{\"error\":\"Chỉ cài đặt được qua Wi-Fi của máy.\"}");
        return;
    }
    lastRequestAt = millis();
    if (test == Test::CONNECTING)
    {
        sendJson(409, "{\"error\":\"Đang kết nối thử, vui lòng đợi.\"}");
        return;
    }
    const String ssid = server->arg("ssid");
    const String pass = server->arg("pass");
    const WifiCredentialRules::Result check = WifiCredentialRules::check(ssid.c_str(), pass.c_str());
    if (check != WifiCredentialRules::Result::OK)
    {
        const char *msg = check == WifiCredentialRules::Result::SSID_EMPTY ? "Chưa nhập tên Wi-Fi." :
                          check == WifiCredentialRules::Result::SSID_TOO_LONG ? "Tên Wi-Fi tối đa 32 ký tự." :
                          check == WifiCredentialRules::Result::PASSWORD_TOO_SHORT ? "Mật khẩu Wi-Fi phải từ 8 ký tự." :
                          check == WifiCredentialRules::Result::PASSWORD_TOO_LONG ? "Mật khẩu Wi-Fi tối đa 63 ký tự." :
                                                                                   "Ký tự không hợp lệ.";
        String body = String("{\"error\":\"") + msg + "\"}";
        sendJson(400, body.c_str());
        return;
    }
    strncpy(pendingSsid, ssid.c_str(), sizeof(pendingSsid) - 1);
    strncpy(pendingPassword, pass.c_str(), sizeof(pendingPassword) - 1);
    Logger::info("Wi-Fi portal: testing '%s' (password %s)", pendingSsid, pendingPassword[0] ? "set" : "none");
    WiFi.disconnect(false);
    WiFi.begin(pendingSsid, pendingPassword[0] ? pendingPassword : nullptr);
    test = Test::CONNECTING;
    testStartedAt = millis();
    sendJson(200, "{\"state\":\"connecting\"}");
}

void WifiPortal::handleStatus()
{
    lastRequestAt = millis();
    const char *state = test == Test::CONNECTING ? "connecting" : test == Test::OK ? "ok" : test == Test::FAILED ? "failed" : "idle";
    char body[48];
    snprintf(body, sizeof(body), "{\"state\":\"%s\"}", state);
    sendJson(200, body);
}

void WifiPortal::handleApiStatus()
{
    // Not counted as activity: a phone left open on the dashboard must not keep the access point up forever.
    char ssid[100] = {};
    WifiCredentialRules::jsonEscape(WiFi.status() == WL_CONNECTED ? WiFi.SSID().c_str() : config->wifiSsid(), ssid, sizeof(ssid));
    char machine[64] = {};
    WifiCredentialRules::jsonEscape(config->machineCode(), machine, sizeof(machine));
    char temp[24];
    if (status.hasTemperature) snprintf(temp, sizeof(temp), "%.2f", status.temperatureC); else snprintf(temp, sizeof(temp), "null");
    char body[640];
    const bool staUp = WiFi.status() == WL_CONNECTED;
    snprintf(body, sizeof(body),
             "{\"machine\":\"%s\",\"fw\":\"%s\",\"uptimeS\":%lu,\"freeHeap\":%lu,"
             "\"wifi\":{\"connected\":%s,\"ssid\":\"%s\",\"ip\":\"%s\",\"rssi\":%d,\"source\":\"%s\",\"envAvailable\":%s,\"supersededByEnv\":%s},"
             "\"mqtt\":{\"connected\":%s,\"configured\":%s},\"state\":\"%s\","
             "\"temp\":{\"value\":%s,\"fault\":%s},\"bowl\":{\"a\":%s,\"b\":%s},\"queued\":%u}",
             machine, AppConfig::FIRMWARE_VERSION, millis() / 1000UL, static_cast<unsigned long>(ESP.getFreeHeap()),
             staUp ? "true" : "false", ssid, staUp ? WiFi.localIP().toString().c_str() : "", staUp ? WiFi.RSSI() : 0,
             config->wifiSource(), config->envWifiAvailable() ? "true" : "false", config->savedWifiSupersededByEnv() ? "true" : "false",
             status.mqttConnected ? "true" : "false", config->mqttHost()[0] != '\0' ? "true" : "false", status.dispenserState,
             temp, status.temperatureFault ? "true" : "false", status.bowlA ? "true" : "false", status.bowlB ? "true" : "false",
             static_cast<unsigned>(status.queuedEvents));
    sendJson(200, body);
}

void WifiPortal::handleUseDefault()
{
    // Changes only from the password-protected access point, not from the store network the machine may still be joined to.
    if (server->client().localIP() != WiFi.softAPIP())
    {
        sendJson(403, "{\"error\":\"Chỉ cài đặt được qua Wi-Fi của máy.\"}");
        return;
    }
    lastRequestAt = millis();
    if (!config->envWifiAvailable())
    {
        sendJson(409, "{\"error\":\"Firmware không có Wi-Fi mặc định.\"}");
        return;
    }
    config->clearSavedWifi();
    Logger::info("Wi-Fi portal: saved Wi-Fi removed, back to the firmware/.env Wi-Fi; rebooting");
    rebootAt = millis() + 2000UL;
    sendJson(200, "{\"state\":\"rebooting\"}");
}

void WifiPortal::loop(bool controllerSafe, bool staConnected)
{
    if (!AppConfig::PORTAL_ENABLED)
    {
        return;
    }
    const unsigned long now = millis();

    if (rebootAt != 0 && now >= rebootAt)
    {
        ESP.restart();
    }

    // BOOT button held: open the portal.
    if (digitalRead(PinConfig::BOOT_BUTTON) == LOW)
    {
        if (buttonDownAt == 0)
        {
            buttonDownAt = now;
        }
        else if (now - buttonDownAt >= AppConfig::PORTAL_BUTTON_HOLD_MS)
        {
            buttonDownAt = now + 0x7FFFFFFFUL; // fire once per press
            openRequested = true;
        }
    }
    else
    {
        buttonDownAt = 0;
    }

    if (staConnected && !running)
    {
        lastStaUpAt = now;
    }
    if (!running && !autoOpened && !openRequested)
    {
        const bool noCredentials = !wifi->hasCredentials();
        const bool unreachable = !staConnected && now - lastStaUpAt >= AppConfig::PORTAL_AUTO_OPEN_AFTER_MS;
        if ((noCredentials && now - bootAt >= 5000UL) || unreachable)
        {
            openRequested = true;
            autoOpened = true; // one automatic opening per boot; the button or WIFI_PORTAL can open it again
        }
    }

    if (!running)
    {
        if (openRequested && controllerSafe)
        {
            openRequested = false;
            start();
        }
        return;
    }

    // Checked before serving a request: a slow phone can hold handleClient() long enough to miss a gate's stop time.
    if (!controllerSafe && test != Test::OK)
    {
        stop("a dispense started"); // the servos always have priority over setup
        return;
    }

    server->handleClient();
    dns->processNextRequest();

    if (test == Test::CONNECTING)
    {
        if (WiFi.status() == WL_CONNECTED)
        {
            if (config->saveWifi(pendingSsid, pendingPassword))
            {
                Logger::info("Wi-Fi portal: '%s' reached, saved; rebooting", pendingSsid);
                test = Test::OK;
                rebootAt = now + 4000UL; // the browser polls /status once more before the AP disappears
            }
            else
            {
                Logger::error("WIFI_PORTAL", "Saving the Wi-Fi settings to NVS failed");
                test = Test::FAILED;
            }
        }
        else if (now - testStartedAt >= AppConfig::PORTAL_CONNECT_TEST_MS)
        {
            Logger::warn("Wi-Fi portal: '%s' not reached, nothing saved", pendingSsid);
            WiFi.disconnect(false);
            test = Test::FAILED;
            pendingPassword[0] = '\0';
        }
    }
    else if (test != Test::OK && now - lastRequestAt >= AppConfig::PORTAL_IDLE_CLOSE_MS)
    {
        stop("no activity");
    }
}
