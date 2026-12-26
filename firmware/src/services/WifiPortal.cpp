#include "WifiPortal.h"

#include <DNSServer.h>
#include <WebServer.h>
#include <WiFi.h>
#include <esp_system.h>

#include <cstring>

#include "app_config.h"
#include "pin_config.h"
#include "services/DeviceConfig.h"
#include "services/MqttService.h"
#include "services/WifiService.h"
#include "utils/Logger.h"
#include "utils/WifiCredentialRules.h"

namespace
{
    constexpr uint8_t DNS_PORT = 53;

    // Vietnamese mobile page: dashboard (polls /api/status) + settings form. Text from the device is always put in with textContent.
    const char PAGE[] PROGMEM = R"HTML(<!doctype html><html lang="vi"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>FreshVend - Máy bán hàng</title>
<style>body{font-family:system-ui,sans-serif;margin:0;background:#f3f6f4;color:#14231a}main{max-width:520px;margin:0 auto;padding:14px}
h1{font-size:1.25rem;margin:4px 0 10px}h2{font-size:1rem;margin:0 0 8px}.card{background:#fff;border-radius:12px;padding:14px;box-shadow:0 1px 4px #0002;margin-bottom:12px}
.grid{display:grid;grid-template-columns:1fr 1fr;gap:8px}.k{background:#eef3ef;border-radius:8px;padding:8px}.k b{display:block;font-size:.75rem;color:#566;font-weight:600}
.k span{font-size:1.05rem;font-weight:700;word-break:break-word}.ok{color:#1a7f45}.bad{color:#b3261e}.warn{color:#a86400}
label{display:block;margin:10px 0 4px;font-weight:600}select,input,button{width:100%;box-sizing:border-box;font-size:1rem;padding:10px;border-radius:8px;border:1px solid #9ab}
button{background:#1a7f45;color:#fff;border:0;margin-top:12px;font-weight:600}button.alt{background:#456}button:disabled{background:#889}
#msg{margin-top:12px;font-weight:600}small{color:#566}summary{font-weight:600;padding:6px 0}
input:disabled,select:disabled{background:#e8ece9;color:#566}.note{background:#fff4dc;border-radius:8px;padding:8px;margin:0 0 8px}</style></head><body><main>
<h1 id="title">FreshVend</h1>
<div class="card"><h2>Trạng thái máy</h2><div class="grid">
<div class="k"><b>Wi-Fi</b><span id="wifi">...</span></div><div class="k"><b>Máy chủ (MQTT)</b><span id="mqtt">...</span></div>
<div class="k"><b>Trạng thái xuất hàng</b><span id="state">...</span></div><div class="k"><b>Nhiệt độ</b><span id="temp">...</span></div>
<div class="k"><b>Công tắc bát A / B</b><span id="bowl">...</span></div><div class="k"><b>Sự kiện chờ gửi</b><span id="queue">...</span></div>
<div class="k"><b>Địa chỉ IP / tín hiệu</b><span id="ip">...</span></div><div class="k"><b>Hoạt động / bộ nhớ trống</b><span id="up">...</span></div>
</div><small id="src"></small><br><small id="board"></small></div>
<div class="card"><h2>Wi-Fi</h2>
<label for="ssid">Mạng Wi-Fi</label><select id="ssid"><option value="">Đang quét...</option></select>
<input id="manual" placeholder="Hoặc nhập tên Wi-Fi (SSID) thủ công" maxlength="32" style="margin-top:6px">
<label for="pw">Mật khẩu Wi-Fi</label><input id="pw" type="password" maxlength="63" autocomplete="off" placeholder="Để trống nếu Wi-Fi không có mật khẩu">
<button id="rescan" class="alt" type="button">Quét lại</button>
<button id="def" class="alt" type="button" style="display:none">Dùng lại Wi-Fi mặc định (.env)</button>
<p><small>Chỉ hỗ trợ Wi-Fi 2.4 GHz.</small></p></div>
<div class="card"><h2>Máy</h2><p id="ro" class="note" style="display:none">Trang tự mở vì mất Wi-Fi nên chỉ sửa được Wi-Fi. Muốn đổi mã máy hoặc máy chủ: giữ nút BOOT trên bo mạch 3 giây.</p>
<label for="code">Mã máy</label><input id="code" maxlength="64" autocapitalize="characters" autocomplete="off" placeholder="Ví dụ FV-02, đúng mã trên trang quản trị">
<label for="mpw">Mật khẩu MQTT <small id="mpwState"></small></label><input id="mpw" type="password" maxlength="64" autocomplete="new-password">
<small id="mpwNote" class="warn" style="display:none">Đổi mã máy hoặc máy chủ thì nhập mật khẩu MQTT của máy đó.</small>
<details id="adv"><summary>Nâng cao: máy chủ MQTT</summary>
<label for="host">Tên máy chủ</label><input id="host" maxlength="64" autocapitalize="none" autocomplete="off">
<label for="port">Cổng</label><input id="port" inputmode="numeric" maxlength="5">
<label for="tls">Mã hóa TLS</label><select id="tls"><option value="1">Có</option><option value="0">Không (chỉ trong mạng LAN tin cậy)</option></select></details></div>
<div class="card"><button id="test" class="alt" type="button" style="margin-top:0">Kiểm tra</button>
<button id="go" type="button">Lưu</button><div id="msg"></div>
<p><small><b>Kiểm tra</b>: chỉ thử đăng nhập máy chủ MQTT, không kiểm tra Wi-Fi mới chọn, không lưu gì. <b>Lưu</b>: lưu ngay rồi khởi động lại, không kiểm tra.</small></p></div>
</main><script>
const $=id=>document.getElementById(id);let busy=false,filled=false,now=null;
function say(t,c){const m=$('msg');m.textContent=t;m.className=c||''}
function set(id,t,c){const e=$(id);e.textContent=t;e.className=c||''}
function moved(){return now&&now.provisioned&&now.access==='full'&&($('code').value.trim().toUpperCase()!==now.machineCode||$('host').value.trim()!==now.broker.host||$('port').value.trim()!==String(now.broker.port)||$('tls').value!==(now.broker.tls?'1':'0'))}
function note(){$('mpwNote').style.display=moved()?'inline':'none'}
['code','host','port','tls'].forEach(i=>$(i).addEventListener('input',note));
async function status(){try{const j=await (await fetch('/api/status')).json();now=j;
 $('title').textContent='FreshVend · '+(j.provisioned?j.machineCode:'chưa cấu hình');
 $('board').textContent='Bo mạch '+j.boardId+' · firmware '+j.fw;
 set('wifi',j.wifi.connected?('Đã kết nối: '+j.wifi.ssid):(j.wifi.ssid?('Chưa kết nối: '+j.wifi.ssid):'Chưa cấu hình'),j.wifi.connected?'ok':'bad');
 set('mqtt',j.mqttConnected?'Đã kết nối':(j.provisioned?'Mất kết nối':'Chưa cấu hình'),j.mqttConnected?'ok':'bad');
 set('state',j.state,j.state==='FAULT'?'bad':'');
 set('temp',j.temp.fault?'Lỗi cảm biến':(j.temp.value===null?'Đang đọc...':j.temp.value.toFixed(1)+' °C'),j.temp.fault?'bad':'');
 set('bowl',(j.bowl.a?'ĐANG CHẠM':'nghỉ')+' / '+(j.bowl.b?'ĐANG CHẠM':'nghỉ'),(j.bowl.a||j.bowl.b)?'warn':'');
 set('queue',String(j.queued),j.queued>0?'warn':'');
 set('ip',j.wifi.connected?(j.wifi.ip+' · '+j.wifi.rssi+' dBm'):'-');
 set('up',Math.floor(j.uptimeS/60)+' phút · '+Math.round(j.freeHeap/1024)+' KB');
 const s={portal:'Wi-Fi hiện tại do nhân viên cài qua trình duyệt.',env:'Wi-Fi hiện tại lấy từ cấu hình lúc nạp firmware (.env).',none:'Chưa có Wi-Fi nào được cấu hình.'};
 $('src').textContent=(s[j.wifi.source]||'')+(j.wifi.supersededByEnv?' (Wi-Fi cũ đã bị thay vì .env mới.)':'');
 $('def').style.display=(j.wifi.source==='portal'&&j.wifi.envAvailable)?'block':'none';
 const full=j.access==='full';$('ro').style.display=full?'none':'block';
 ['code','mpw','host','port','tls'].forEach(i=>$(i).disabled=!full);
 $('mpwState').textContent=j.mqttPasswordSet?'(đã đặt)':'(chưa đặt)';
 $('mpw').placeholder=j.mqttPasswordSet?'Để trống để giữ mật khẩu đã đặt':'Mật khẩu của máy này trên máy chủ';
 if(!filled){filled=true;$('code').value=j.machineCode;$('host').value=j.broker.host;$('port').value=j.broker.port;$('tls').value=j.broker.tls?'1':'0';if(!j.broker.host)$('adv').open=true}
 note()}catch(e){}}
function keepOption(){return now&&now.wifi.source!=='none'?'-- giữ Wi-Fi hiện tại --':'-- chọn Wi-Fi --'}
async function scan(){$('ssid').innerHTML='<option value="">Đang quét...</option>';
 try{for(let i=0;i<12;i++){const j=await (await fetch('/scan')).json();
  if(j.scanning){await new Promise(s=>setTimeout(s,1000));continue}
  const s=$('ssid');s.innerHTML='<option value=""></option>';s.firstChild.textContent=keepOption();
  j.networks.forEach(n=>{const o=document.createElement('option');o.value=n.ssid;o.textContent=n.ssid+(n.open?' (mở)':'')+'  '+n.rssi+' dBm';s.appendChild(o)});return}
 }catch(e){}$('ssid').innerHTML='<option value="">Không quét được, hãy nhập tay</option>'}
function lock(b){busy=b;$('go').disabled=$('test').disabled=b}
function done(){lock(false)}
const STEP={wifi:'Máy chưa có mạng, đang vào Wi-Fi để kiểm tra MQTT...',clock:'Đang lấy giờ để kiểm tra MQTT...',mqtt:'Đang đăng nhập máy chủ MQTT...'};
async function poll(){let lost=0;for(let i=0;i<90&&lost<20;i++){await new Promise(s=>setTimeout(s,1000));
 try{const j=await (await fetch('/status')).json();lost=0;
  if(STEP[j.state])say(STEP[j.state],'');
  if(j.state==='passed'){say('Đăng nhập MQTT thành công. Chưa lưu: bấm Lưu để dùng.','ok');done();return}
  if(j.state==='failed'){say(j.error,'bad');done();return}
  if(j.state==='idle'){say('Máy đã dừng kiểm tra, hãy thử lại.','bad');done();return}
 }catch(e){lost++}}
 say('Mất kết nối với máy. Hãy vào lại Wi-Fi của máy để xem kết quả.','');done()}
async function send(path){if(busy)return;const ssid=$('manual').value.trim()||$('ssid').value;
 const f={ssid:ssid,pass:ssid?$('pw').value:''};
 if(now&&now.access==='full')Object.assign(f,{machineCode:$('code').value.trim(),mqttPassword:$('mpw').value,mqttHost:$('host').value.trim(),mqttPort:$('port').value.trim(),mqttTls:$('tls').value});
 lock(true);say('Đang gửi...','');
 try{const r=await fetch(path,{method:'POST',body:new URLSearchParams(f)});const j=await r.json();
  if(!r.ok){say(j.error||'Lỗi','bad');done();return}
  if(path==='/test')poll();else say('Đã lưu. Máy đang khởi động lại để dùng cấu hình mới.','ok')}
 catch(e){say('Lỗi mạng, thử lại.','bad');done()}}
$('test').onclick=()=>send('/test');$('go').onclick=()=>send('/save');
$('def').onclick=async()=>{if(!confirm('Quay lại Wi-Fi mặc định trong firmware? Máy sẽ khởi động lại.'))return;
 try{await fetch('/use-default',{method:'POST'});say('Đang khởi động lại với Wi-Fi mặc định...','ok')}catch(e){say('Lỗi mạng, thử lại.','bad')}};
$('rescan').onclick=scan;status().then(scan);setInterval(()=>{if(!busy)status()},3000);
</script></body></html>)HTML";

    const char *message(WifiCredentialRules::Result result)
    {
        switch (result)
        {
        case WifiCredentialRules::Result::SSID_EMPTY: return "Chưa chọn hoặc nhập tên Wi-Fi.";
        case WifiCredentialRules::Result::SSID_TOO_LONG: return "Tên Wi-Fi tối đa 32 ký tự.";
        case WifiCredentialRules::Result::PASSWORD_TOO_SHORT: return "Mật khẩu Wi-Fi phải từ 8 ký tự.";
        case WifiCredentialRules::Result::PASSWORD_TOO_LONG: return "Mật khẩu Wi-Fi tối đa 63 ký tự.";
        default: return "Tên hoặc mật khẩu Wi-Fi có ký tự không hợp lệ.";
        }
    }

    const char *message(ProvisioningRules::Result result)
    {
        switch (result)
        {
        case ProvisioningRules::Result::READ_ONLY: return "Trang tự mở vì mất Wi-Fi nên chỉ sửa được Wi-Fi. Giữ nút BOOT 3 giây để sửa phần khác.";
        case ProvisioningRules::Result::CODE_EMPTY: return "Chưa nhập mã máy.";
        case ProvisioningRules::Result::CODE_INVALID: return "Mã máy chỉ gồm chữ không dấu, số, dấu - và _ (tối đa 64 ký tự).";
        case ProvisioningRules::Result::PASSWORD_EMPTY: return "Chưa nhập mật khẩu MQTT.";
        case ProvisioningRules::Result::PASSWORD_INVALID: return "Mật khẩu MQTT tối đa 64 ký tự và không có ký tự điều khiển.";
        case ProvisioningRules::Result::HOST_EMPTY: return "Chưa nhập máy chủ MQTT (mục Nâng cao).";
        case ProvisioningRules::Result::HOST_INVALID: return "Tên máy chủ MQTT không hợp lệ.";
        case ProvisioningRules::Result::PORT_INVALID: return "Cổng MQTT phải từ 1 đến 65535.";
        case ProvisioningRules::Result::TLS_NEEDS_NAME: return "Khi dùng TLS phải nhập tên miền của máy chủ, không dùng địa chỉ IP.";
        case ProvisioningRules::Result::PASSWORD_NEEDED: return "Đổi mã máy hoặc máy chủ thì phải nhập mật khẩu MQTT của máy đó.";
        default: return "";
        }
    }

    template <size_t N>
    void copyText(char (&out)[N], const char *in)
    {
        memset(out, 0, N);
        strncpy(out, in, N - 1);
    }

    const char *jsonBool(bool value) { return value ? "true" : "false"; }
}

void WifiPortal::begin(DeviceConfig &cfg, WifiService &wifiService)
{
    config = &cfg;
    wifi = &wifiService;
    lastStaUpAt = millis();
    pinMode(PinConfig::BOOT_BUTTON, INPUT_PULLUP);
}

void WifiPortal::sendJson(int code, const char *json)
{
    server->sendHeader("Cache-Control", "no-store");
    server->send(code, "application/json", json);
}

void WifiPortal::sendError(int code, const char *text)
{
    const String body = String("{\"error\":\"") + text + "\"}";
    sendJson(code, body.c_str());
}

// Served to the password-protected access point only, not to the shop network the machine may still be joined to.
bool WifiPortal::fromAccessPoint()
{
    if (server->client().localIP() == WiFi.softAPIP())
    {
        return true;
    }
    sendError(403, "Chỉ cài đặt được qua Wi-Fi của máy.");
    return false;
}

void WifiPortal::start(bool everything)
{
    wifi->pause(true);
    WiFi.mode(WIFI_AP_STA);
    if (!WiFi.softAP(config->portalSsid(), config->portalPassword(), 1, 0, 2))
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
    server->on("/test", HTTP_POST, [this]() { handleTest(); });
    server->on("/save", HTTP_POST, [this]() { handleSave(); });
    server->on("/status", HTTP_GET, [this]() { handleStatus(); });
    server->on("/api/status", HTTP_GET, [this]() { handleApiStatus(); });
    server->on("/use-default", HTTP_POST, [this]() { handleUseDefault(); });
    server->onNotFound([this]() { handleRedirect(); }); // captive-portal probes (generate_204, hotspot-detect, ...)
    server->begin();
    WiFi.scanNetworks(true);
    running = true;
    fullAccess = everything;
    test = Test::NONE;
    lastRequestAt = millis();
    Logger::info("Staff portal open (%s): join '%s' then browse to http://%s", everything ? "all settings" : "Wi-Fi only", config->portalSsid(),
                 WiFi.softAPIP().toString().c_str());
}

void WifiPortal::stop(const char *why)
{
    if (!running)
    {
        return;
    }
    Logger::info("Staff portal closed (%s)", why);
    server->stop();
    dns->stop();
    delete server;
    delete dns;
    server = nullptr;
    dns = nullptr;
    WiFi.softAPdisconnect(true);
    WiFi.mode(WIFI_STA);
    running = false;
    fullAccess = false;
    test = Test::NONE;
    forgetTyped();
    lastStaUpAt = millis();
    wifi->pause(false);
}

void WifiPortal::forgetTyped()
{
    memset(pendingPassword, 0, sizeof(pendingPassword));
    memset(pendingIdentity.mqttPassword, 0, sizeof(pendingIdentity.mqttPassword));
}

void WifiPortal::handleRoot()
{
    if (!fromAccessPoint())
    {
        return;
    }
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
    if (!fromAccessPoint())
    {
        return;
    }
    lastRequestAt = millis();
    const int n = WiFi.scanComplete();
    if (n == WIFI_SCAN_RUNNING)
    {
        sendJson(200, "{\"scanning\":true}");
        return;
    }
    if (n < 0)
    {
        if (!testing())
        {
            WiFi.scanNetworks(true); // a scan would disturb the connection being tested
        }
        sendJson(200, "{\"scanning\":true}");
        return;
    }
    String out;
    out.reserve(1400);
    out += "{\"scanning\":false,\"networks\":[";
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

bool WifiPortal::ready()
{
    if (!fromAccessPoint())
    {
        return false;
    }
    lastRequestAt = millis();
    if (testing())
    {
        sendError(409, "Đang kiểm tra, vui lòng đợi.");
        return false;
    }
    if (rebootAt != 0)
    {
        sendError(409, "Máy đang khởi động lại.");
        return false;
    }
    return true;
}

bool WifiPortal::readWifi()
{
    // An empty name keeps the one in use.
    const String ssid = server->arg("ssid");
    const String pass = server->arg("pass");
    const bool keepWifi = ssid.length() == 0 && config->wifiSsid()[0] != '\0';
    if (!keepWifi)
    {
        const WifiCredentialRules::Result check = WifiCredentialRules::check(ssid.c_str(), pass.c_str());
        if (check != WifiCredentialRules::Result::OK)
        {
            sendError(400, message(check));
            return false;
        }
    }
    copyText(pendingSsid, keepWifi ? config->wifiSsid() : ssid.c_str());
    copyText(pendingPassword, keepWifi ? config->wifiPassword() : pass.c_str());
    wifiChanged = strcmp(pendingSsid, config->wifiSsid()) != 0 || strcmp(pendingPassword, config->wifiPassword()) != 0;
    return true;
}

bool WifiPortal::readIdentity()
{
    const String code = server->arg("machineCode"), mqttPassword = server->arg("mqttPassword");
    const String host = server->arg("mqttHost"), port = server->arg("mqttPort"), tls = server->arg("mqttTls");
    ProvisioningRules::Form form;
    form.machineCode = code.c_str();
    form.mqttPassword = mqttPassword.c_str();
    form.host = host.c_str();
    form.port = port.c_str();
    form.tls = tls.c_str();
    const ProvisioningRules::Result result = ProvisioningRules::resolve(config->identity(), fullAccess, form, pendingIdentity, identityChanged);
    if (result != ProvisioningRules::Result::OK)
    {
        forgetTyped();
        sendError(result == ProvisioningRules::Result::READ_ONLY ? 403 : 400, message(result));
        return false;
    }
    return true;
}

void WifiPortal::handleSave()
{
    if (!ready() || !readWifi() || !readIdentity())
    {
        return;
    }
    const bool saved = config->save(pendingSsid, pendingPassword, wifiChanged, pendingIdentity, identityChanged);
    forgetTyped();
    if (!saved)
    {
        Logger::error("WIFI_PORTAL", "Saving the settings failed");
        sendError(500, "Không ghi được vào bộ nhớ của máy.");
        return;
    }
    Logger::info("Staff portal: settings saved (machine %s, Wi-Fi '%s'); rebooting", pendingIdentity.machineCode, pendingSsid);
    rebootAt = millis() + AppConfig::PORTAL_REBOOT_DELAY_MS;
    sendJson(200, "{\"state\":\"saved\"}");
}

void WifiPortal::handleTest()
{
    if (!ready() || !readIdentity())
    {
        return;
    }
    wifiWasUp = WiFi.status() == WL_CONNECTED;
    if (!wifiWasUp)
    {
        if (server->arg("ssid").length() == 0 && config->wifiSsid()[0] == '\0')
        {
            forgetTyped();
            sendError(400, "Máy chưa có mạng nên chưa kiểm tra được MQTT. Hãy chọn Wi-Fi và nhập mật khẩu Wi-Fi trước.");
            return;
        }
        if (!readWifi())
        {
            forgetTyped();
            return;
        }
    }
    Logger::info("Staff portal: testing the broker login of %s at %s:%u", pendingIdentity.machineCode, pendingIdentity.host,
                 pendingIdentity.port);
    WiFi.scanDelete();
    testError = "";
    if (wifiWasUp)
    {
        enter(pendingIdentity.tls ? Test::CLOCK : Test::MQTT);
    }
    else
    {
        WiFi.disconnect(false);
        WiFi.begin(pendingSsid, pendingPassword[0] ? pendingPassword : nullptr);
        enter(Test::WIFI);
    }
    sendJson(200, "{\"state\":\"testing\"}");
}

void WifiPortal::handleStatus()
{
    if (!fromAccessPoint())
    {
        return;
    }
    lastRequestAt = millis();
    const char *state = "idle";
    switch (test)
    {
    case Test::NONE: state = "idle"; break;
    case Test::WIFI: state = "wifi"; break;
    case Test::CLOCK: state = "clock"; break;
    case Test::MQTT: state = "mqtt"; break;
    case Test::PASSED: state = "passed"; break;
    case Test::FAILED: state = "failed"; break;
    }
    char body[420]; // machine code and host hold only letters, digits, - _ and .: nothing to escape
    snprintf(body, sizeof(body), "{\"state\":\"%s\",\"error\":\"%s\",\"machineCode\":\"%s\",\"provisioned\":%s,\"broker\":\"%s:%u\",\"mqttConnected\":%s}",
             state, testError, config->machineCode(), jsonBool(config->provisioned()), config->mqttHost(), config->mqttPort(),
             jsonBool(status.mqttConnected));
    sendJson(200, body);
}

void WifiPortal::handleApiStatus()
{
    if (!fromAccessPoint())
    {
        return;
    }
    // Not counted as activity: a phone left open on the dashboard must not keep the access point up forever.
    const bool staUp = WiFi.status() == WL_CONNECTED;
    char ssid[200] = {};
    if (!WifiCredentialRules::jsonEscape(staUp ? WiFi.SSID().c_str() : config->wifiSsid(), ssid, sizeof(ssid)))
    {
        ssid[0] = '\0';
    }
    char temp[24];
    if (status.hasTemperature) snprintf(temp, sizeof(temp), "%.2f", status.temperatureC); else snprintf(temp, sizeof(temp), "null");
    char body[1100];
    snprintf(body, sizeof(body),
             "{\"machineCode\":\"%s\",\"provisioned\":%s,\"access\":\"%s\",\"boardId\":\"%s\",\"fw\":\"%s\",\"uptimeS\":%lu,\"freeHeap\":%lu,"
             "\"wifi\":{\"connected\":%s,\"ssid\":\"%s\",\"ip\":\"%s\",\"rssi\":%d,\"source\":\"%s\",\"envAvailable\":%s,\"supersededByEnv\":%s},"
             "\"broker\":{\"host\":\"%s\",\"port\":%u,\"tls\":%s},\"mqttConnected\":%s,\"mqttPasswordSet\":%s,\"state\":\"%s\","
             "\"temp\":{\"value\":%s,\"fault\":%s},\"bowl\":{\"a\":%s,\"b\":%s},\"queued\":%u}",
             config->machineCode(), jsonBool(config->provisioned()), fullAccess || !config->provisioned() ? "full" : "wifi", config->boardId(),
             AppConfig::FIRMWARE_VERSION, millis() / 1000UL, static_cast<unsigned long>(ESP.getFreeHeap()), jsonBool(staUp), ssid,
             staUp ? WiFi.localIP().toString().c_str() : "", staUp ? WiFi.RSSI() : 0, config->wifiSource(), jsonBool(config->envWifiAvailable()),
             jsonBool(config->savedWifiSupersededByEnv()), config->mqttHost(), config->mqttPort(), jsonBool(config->mqttTls()),
             jsonBool(status.mqttConnected), jsonBool(config->mqttPassword()[0] != '\0'), status.dispenserState, temp,
             jsonBool(status.temperatureFault), jsonBool(status.bowlA), jsonBool(status.bowlB), static_cast<unsigned>(status.queuedEvents));
    sendJson(200, body);
}

void WifiPortal::handleUseDefault()
{
    if (!fromAccessPoint())
    {
        return;
    }
    lastRequestAt = millis();
    if (testing())
    {
        sendError(409, "Đang kiểm tra, vui lòng đợi.");
        return;
    }
    if (!config->envWifiAvailable())
    {
        sendError(409, "Firmware không có Wi-Fi mặc định.");
        return;
    }
    config->clearSavedWifi();
    Logger::info("Staff portal: saved Wi-Fi removed, back to the firmware/.env Wi-Fi; rebooting");
    rebootAt = millis() + 2000UL;
    sendJson(200, "{\"state\":\"rebooting\"}");
}

void WifiPortal::enter(Test next)
{
    test = next;
    testStartedAt = millis();
}

// Passed or not, nothing is saved. A Wi-Fi joined only for the test is left again, for the saved one when there is one.
void WifiPortal::finish(Test result, const char *text)
{
    Logger::info("Staff portal: the test %s", result == Test::PASSED ? "passed" : "failed");
    testError = text;
    enter(result);
    forgetTyped();
    if (!wifiWasUp && (wifiChanged || WiFi.status() != WL_CONNECTED))
    {
        WiFi.disconnect(false);
        if (config->wifiSsid()[0] != '\0')
        {
            WiFi.begin(config->wifiSsid(), config->wifiPassword()[0] ? config->wifiPassword() : nullptr);
        }
    }
}

// One step of the test per loop(), so the page is served in between. Only the broker login itself blocks.
void WifiPortal::stepTest()
{
    const unsigned long waited = millis() - testStartedAt;
    switch (test)
    {
    case Test::WIFI:
        if (WiFi.status() == WL_CONNECTED && WiFi.SSID() == pendingSsid)
        {
            enter(pendingIdentity.tls ? Test::CLOCK : Test::MQTT);
        }
        else if (waited >= AppConfig::PORTAL_CONNECT_TEST_MS)
        {
            finish(Test::FAILED, "Chưa kiểm tra được MQTT vì máy không vào được Wi-Fi: sai mật khẩu Wi-Fi hoặc không thấy mạng (chỉ hỗ trợ 2.4 GHz).");
        }
        break;
    case Test::CLOCK:
        if (MqttService::clockSet())
        {
            enter(Test::MQTT);
        }
        else if (waited >= AppConfig::MQTT_TEST_TIMEOUT_MS)
        {
            finish(Test::FAILED, "Không tới được máy chủ MQTT: Wi-Fi này không cho máy lấy giờ từ Internet (NTP).");
        }
        break;
    case Test::MQTT:
        if (waited < 1500UL)
        {
            break; // the page shows this step before the login blocks the loop
        }
        switch (MqttService::testCredentials(pendingIdentity.host, pendingIdentity.port, pendingIdentity.tls, pendingIdentity.machineCode,
                                             pendingIdentity.mqttPassword, AppConfig::MQTT_TEST_TIMEOUT_MS))
        {
        case MqttService::LoginResult::OK:
            finish(Test::PASSED, "");
            break;
        case MqttService::LoginResult::BAD_CREDENTIALS:
            finish(Test::FAILED, "Sai mã máy hoặc mật khẩu MQTT.");
            break;
        case MqttService::LoginResult::UNREACHABLE:
            finish(Test::FAILED, "Không tới được máy chủ MQTT.");
            break;
        }
        lastRequestAt = millis();
        break;
    default:
        break;
    }
}

void WifiPortal::loop(bool controllerSafe, bool staConnected)
{
    const unsigned long now = millis();

    switch (button.update(digitalRead(PinConfig::BOOT_BUTTON) == LOW, now))
    {
    case HoldButton::Event::SHORT_HOLD:
        Serial.println("# BOOT held 3 s: staff portal. Keep holding to 10 s for a factory reset");
        openRequested = true;
        break;
    case HoldButton::Event::LONG_HOLD:
        Serial.println("# BOOT held 10 s: factory reset");
        resetRequested = true;
        break;
    default:
        break;
    }

    // Never while a gate moves: a reboot would leave it half open.
    if (controllerSafe && resetRequested)
    {
        resetRequested = false;
        if (config->factoryReset())
        {
            Logger::warn("Factory reset: Wi-Fi and machine identity erased (portal password and gate states kept); rebooting");
            Serial.flush();
            ESP.restart();
        }
        Logger::error("WIFI_PORTAL", "Factory reset failed: the settings could not be erased");
    }
    if (controllerSafe && rebootAt != 0 && static_cast<long>(now - rebootAt) >= 0)
    {
        Serial.flush();
        ESP.restart();
    }

    if (staConnected && !running)
    {
        lastStaUpAt = now;
        autoOpened = false; // a later outage opens it again
    }
    const bool stayOpen = !config->provisioned() || !wifi->hasCredentials();
    if (openRequested && controllerSafe)
    {
        openRequested = false;
        if (!running)
        {
            start(true);
        }
        else if (!fullAccess)
        {
            fullAccess = true; // it had opened by itself; now someone is at the machine
            Logger::info("Staff portal: all settings can be changed now");
        }
    }
    else if (!running && controllerSafe && rebootAt == 0 &&
             (stayOpen || (!autoOpened && !staConnected && now - lastStaUpAt >= AppConfig::PORTAL_AUTO_OPEN_AFTER_MS)))
    {
        autoOpened = true; // once per outage; the button or WIFI_PORTAL can open it again
        start(!config->provisioned());
    }
    if (!running)
    {
        return;
    }

    // Checked before serving a request: a slow phone can hold handleClient() long enough to miss a gate's stop time.
    if (!controllerSafe && rebootAt == 0)
    {
        stop("a gate command started"); // the servos always have priority over setup
        return;
    }

    server->handleClient();
    dns->processNextRequest();
    stepTest();
    if (!testing() && !stayOpen && millis() - lastRequestAt >= AppConfig::PORTAL_IDLE_CLOSE_MS)
    {
        stop("no activity");
    }
}
