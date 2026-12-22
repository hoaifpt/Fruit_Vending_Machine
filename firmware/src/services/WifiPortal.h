#pragma once

#include <Arduino.h>

class DeviceConfig;
class WifiService;
class WebServer;
class DNSServer;

// Staff dashboard + Wi-Fi setup in a browser. The page shows the machine state (Wi-Fi, MQTT, dispenser, temperature, bowl contacts) and the Wi-Fi form.
// Opens a WPA2 access point "FreshVend-<machine>" (password FV_PORTAL_PASSWORD from firmware/.env);
// the staff phone joins it, the captive-portal page (or http://192.168.4.1) lists the Wi-Fi networks in range, takes the password,
// tests it for AppConfig::PORTAL_CONNECT_TEST_MS and only then saves it to NVS and reboots. A wrong password is never saved, so the
// machine keeps its working settings. Never moves a servo; opens only while the dispenser is IDLE or FAULT.
//
// Opens when: nothing is configured, the Wi-Fi stays unreachable for PORTAL_AUTO_OPEN_AFTER_MS, BOOT (GPIO0) is held
// PORTAL_BUTTON_HOLD_MS, or the Serial command WIFI_PORTAL is typed. Closes after PORTAL_IDLE_CLOSE_MS without a request.
// Built in only when FV_PORTAL_PASSWORD has 8..63 characters (AppConfig::PORTAL_ENABLED).
class WifiPortal
{
public:
    void begin(DeviceConfig &config, WifiService &wifi);
    // controllerSafe: dispenser IDLE or FAULT. staConnected: station Wi-Fi up.
    void loop(bool controllerSafe, bool staConnected);
    void requestOpen() { openRequested = true; }

    // What the dashboard shows besides the Wi-Fi: filled by main.cpp every loop (copy only, no work here).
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

private:
    enum class Test : uint8_t { NONE, CONNECTING, OK, FAILED };

    void start();
    void stop(const char *why);
    void handleRoot();
    void handleScan();
    void handleSave();
    void handleStatus();
    void handleApiStatus();
    void handleUseDefault();
    void handleRedirect();
    void sendJson(int code, const char *json);

    DeviceConfig *config = nullptr;
    WifiService *wifi = nullptr;
    WebServer *server = nullptr;
    DNSServer *dns = nullptr;
    Status status;
    bool running = false;
    bool openRequested = false;
    bool autoOpened = false;
    unsigned long bootAt = 0;
    unsigned long lastStaUpAt = 0;
    unsigned long lastRequestAt = 0;
    unsigned long buttonDownAt = 0;
    unsigned long testStartedAt = 0;
    unsigned long rebootAt = 0;
    Test test = Test::NONE;
    char pendingSsid[33] = {};
    char pendingPassword[64] = {};
    char apName[40] = {};
};
