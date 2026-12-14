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

    // Vietnamese mobile page. SSIDs are put in with textContent / option.value, never as HTML.
    const char PAGE[] PROGMEM = R"HTML(<!doctype html><html lang="vi"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>FreshVend - Cài đặt Wi-Fi</title>
<style>body{font-family:system-ui,sans-serif;margin:0;background:#f3f6f4;color:#14231a}main{max-width:460px;margin:0 auto;padding:16px}
h1{font-size:1.25rem}.card{background:#fff;border-radius:12px;padding:16px;box-shadow:0 1px 4px #0002}
label{display:block;margin:12px 0 4px;font-weight:600}select,input,button{width:100%;box-sizing:border-box;font-size:1rem;padding:10px;border-radius:8px;border:1px solid #9ab}
button{background:#1a7f45;color:#fff;border:0;margin-top:16px;font-weight:600}button:disabled{background:#889}
#msg{margin-top:14px;font-weight:600}.err{color:#b3261e}.ok{color:#1a7f45}small{color:#566}</style></head><body><main>
<h1>FreshVend · Cài đặt Wi-Fi</h1><div class="card">
<small id="mc"></small>
<label for="ssid">Mạng Wi-Fi</label><select id="ssid"><option value="">Đang quét...</option></select>
<input id="manual" placeholder="Hoặc nhập tên Wi-Fi (SSID) thủ công" maxlength="32" style="margin-top:6px">
<label for="pw">Mật khẩu Wi-Fi</label><input id="pw" type="password" maxlength="63" autocomplete="off" placeholder="Để trống nếu Wi-Fi không có mật khẩu">
<button id="rescan" type="button" style="background:#456">Quét lại</button>
<button id="go" type="button">Kết nối &amp; lưu</button><div id="msg"></div></div>
<p><small>Chỉ hỗ trợ Wi-Fi 2.4 GHz. Máy chỉ lưu cấu hình sau khi kết nối thử thành công, rồi tự khởi động lại.</small></p></main>
<script>
const $=id=>document.getElementById(id);let busy=false;
function say(t,c){const m=$('msg');m.textContent=t;m.className=c||''}
async function scan(){$('ssid').innerHTML='<option value="">Đang quét...</option>';
 try{for(let i=0;i<12;i++){const r=await fetch('/scan');const j=await r.json();
  if(j.scanning){await new Promise(s=>setTimeout(s,1000));continue}
  const s=$('ssid');s.innerHTML='<option value="">-- chọn Wi-Fi --</option>';
  j.networks.forEach(n=>{const o=document.createElement('option');o.value=n.ssid;o.textContent=n.ssid+(n.open?' (mở)':'')+'  '+n.rssi+' dBm';s.appendChild(o)});
  if(j.machine)$('mc').textContent='Máy: '+j.machine;return}
 }catch(e){}$('ssid').innerHTML='<option value="">Không quét được, hãy nhập tay</option>'}
async function poll(){for(let i=0;i<40;i++){await new Promise(s=>setTimeout(s,1000));
 try{const j=await (await fetch('/status')).json();
  if(j.state==='ok'){say('Đã kết nối và lưu. Máy đang khởi động lại, vài giây nữa sẽ hoạt động.','ok');return}
  if(j.state==='failed'){say('Không kết nối được. Kiểm tra tên/mật khẩu Wi-Fi (chỉ 2.4 GHz) rồi thử lại. Chưa lưu gì.','err');busy=false;$('go').disabled=false;return}
 }catch(e){}}
 say('Mất kết nối với máy, nếu đã khởi động lại thì cấu hình đã được lưu.','')}
$('go').onclick=async()=>{if(busy)return;const ssid=$('manual').value.trim()||$('ssid').value;
 if(!ssid){say('Hãy chọn hoặc nhập tên Wi-Fi.','err');return}
 busy=true;$('go').disabled=true;say('Đang kết nối thử...','');
 const body=new URLSearchParams({ssid:ssid,pass:$('pw').value});
 try{const r=await fetch('/save',{method:'POST',body:body});const j=await r.json();
  if(!r.ok){say(j.error||'Lỗi','err');busy=false;$('go').disabled=false;return}poll()}
 catch(e){say('Lỗi mạng, thử lại.','err');busy=false;$('go').disabled=false}};
$('rescan').onclick=scan;scan();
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
    else if (!controllerSafe && test != Test::OK)
    {
        stop("a dispense started"); // the servos always have priority over setup
    }
}
