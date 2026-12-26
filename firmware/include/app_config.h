
#pragma once

#include <Arduino.h>

// Wi-Fi / MQTT settings: defined by scripts/device_env.py from firmware/.env at build time (see firmware/.env.example).
// The defaults below only apply when building without that script (Serial-only firmware).

#ifndef APP_WIFI_SSID
#define APP_WIFI_SSID ""
#endif

#ifndef APP_WIFI_PASSWORD
#define APP_WIFI_PASSWORD ""
#endif

#ifndef APP_MQTT_HOST
#define APP_MQTT_HOST ""
#endif

#ifndef APP_MQTT_PORT
#define APP_MQTT_PORT 8883
#endif

// MQTT over TLS (staging / production, port 8883, broker host name not IP). Plain MQTT only on a trusted LAN (1883).
#ifndef APP_MQTT_TLS
#define APP_MQTT_TLS (APP_MQTT_PORT == 8883)
#endif

// Machine code registered in the backend (uppercase). It is also the MQTT username and client id (api-contract/mqtt-contract.md).
#ifndef APP_MACHINE_CODE
#define APP_MACHINE_CODE ""
#endif

#ifndef APP_MQTT_PASSWORD
#define APP_MQTT_PASSWORD ""
#endif

namespace AppConfig
{
    constexpr char FIRMWARE_VERSION[] = "0.6.0";

    // Continuous-rotation servos: a gate opens by turning for SERVO_OPEN_TIME_MS and closes by turning back for
    // SERVO_CLOSE_TIME_MS, then stops.
    // Calibrate these on the real mechanism (Serial command: SERVO <n> <pulseUs> <ms>).
    constexpr unsigned long SERVO_OPEN_TIME_MS = 600;   // calibrated on the real gates (2026-10-23): 2000 us for 600 ms opens
    constexpr unsigned long SERVO_CLOSE_TIME_MS = 600;  // 1000 us for 600 ms closes (was 700 ms, shortened 2026-12-22)
    constexpr unsigned long LOCK_UPPER_TIME_MS = 250;   // ensure upper gate is locked tight before opening lower gate
    constexpr int SERVO_STOP_US = 1500;
    constexpr int SERVO_OPEN_US = 2000;
    constexpr int SERVO_CLOSE_US = 1000;
    constexpr int SERVO_MIN_US = 1000;
    constexpr int SERVO_MAX_US = 2000;
    constexpr unsigned long SERVO_TEST_MAX_MS = 15000;

    // Servos whose turning direction is reversed, as a bit mask (bit 0 = servo 1 ... bit 3 = servo 4).
    // A reversed servo gets the mirrored pulse around SERVO_STOP_US for open/close (2000 us <-> 1000 us), so it turns the
    // other way. 0b1111 = all four reversed, 0b0000 = original direction. Raw calibration pulses (SERVO <n> <us> <ms>) are not changed.
    constexpr uint8_t SERVO_REVERSE_MASK = 0b1111;

    // Gates, as a bit mask of servo numbers (bit 0 = servo 1 on GPIO 18, bit 1 = servo 2 on GPIO 19, bit 2 = servo 3 on GPIO 21, bit 3 = servo 4 on GPIO 22).
    // Column 1: Servo 1 = lower gate, Servo 2 = upper gate
    constexpr uint8_t LOWER_GATE_COL1 = 0b0001;
    constexpr uint8_t UPPER_GATE_COL1 = 0b0010;

    // Column 2: Servo 3 = lower gate, Servo 4 = upper gate
    constexpr uint8_t LOWER_GATE_COL2 = 0b0100;
    constexpr uint8_t UPPER_GATE_COL2 = 0b1000;

    constexpr uint8_t COLUMN_A_LOWER_SERVOS = LOWER_GATE_COL1;
    constexpr uint8_t COLUMN_A_UPPER_SERVOS = UPPER_GATE_COL1;
    constexpr uint8_t COLUMN_B_LOWER_SERVOS = LOWER_GATE_COL2;
    constexpr uint8_t COLUMN_B_UPPER_SERVOS = UPPER_GATE_COL2;

    // Legacy default mappings
    constexpr uint8_t LOWER_GATE_SERVOS = LOWER_GATE_COL1;
    constexpr uint8_t UPPER_GATE_SERVOS = UPPER_GATE_COL1;

    // Dispense cycle (FIFO 2-gate mechanism):
    // 1. Lock upper -> 2. Lower opens -> 3. Bowl falls -> 4. Lower closes ->
    // 5. PAUSE ~5s between mechanisms ->
    // 6. Upper opens -> 7. Next bowl falls into position -> 8. Upper closes.
    constexpr unsigned long DISPENSE_HOLD_MS = 700;           // lower gate kept open while the bowl falls out
    constexpr unsigned long GATE_TRANSITION_PAUSE_MS = 3000;  // 3 seconds delay between the 2 mechanisms
    constexpr unsigned long REFILL_HOLD_MS = 700;             // upper gate kept open while next bowl falls into position
    constexpr unsigned long MAINTENANCE_REMOVE_ITEM_HOLD_MS = 1200;
    constexpr unsigned long MAINTENANCE_EMPTY_COLUMN_HOLD_MS = 5000;

    // Contacts (SensorDriver). FV-CTRL Rev-S3: J11/J12 pin 3 passes the 1k/2k divider R16/R17 (idle 0 V), so a bowl contact wired
    // +5 V (pin 1) -> NO -> SENSE (pin 3) is active HIGH; J10 has no pull-up, a NO contact to GND is active LOW (internal pull-up).
    // Wire a bowl contact the other way (NC, or a push-pull module that drives LOW) and change DROP_ACTIVE_LEVEL.
    constexpr uint8_t DROP_ACTIVE_LEVEL = HIGH;
    constexpr uint8_t LIMIT_ACTIVE_LEVEL = LOW;
    constexpr uint32_t SENSOR_DEBOUNCE_US = 5000;   // edges within 5 ms of an accepted change are contact bounce
    constexpr uint32_t SENSOR_MIN_PRESS_US = 2000;  // a shorter closure is electrical noise, never reported
    // A bowl switch closed this long is stuck, or a bowl rests on the lever (the customer has not taken it): FAULT IR_SENSOR_STUCK.
    constexpr uint32_t DROP_STUCK_MS = 120000;
    // A bowl contact closing while the controller is idle (and not just after a cycle) is reported once per this time.
    constexpr unsigned long UNEXPECTED_BOWL_REPORT_GAP_MS = 60000;
    // With no dispense running, at most one BOWL_SENSOR_TRIGGERED per column in this time; the skipped presses are counted in `suppressed`.
    constexpr unsigned long BOWL_IDLE_MIN_GAP_MS = 5000;
    constexpr unsigned long BOWL_AFTER_CYCLE_GRACE_MS = 3000;
    // Cabinet air changes over minutes, not seconds: read every 5 s, send the median of the last 5 readings once a minute
    // (contract §5.3), earlier when it moved TEMPERATURE_REPORT_DELTA_C since the last one sent (never closer than 15 s: the backend
    // drops readings less than 10 s apart).
    constexpr unsigned long TEMPERATURE_READ_INTERVAL_MS = 5000;
    constexpr unsigned long TELEMETRY_INTERVAL_MS = 60000;
    constexpr uint8_t TEMPERATURE_MEDIAN_WINDOW = 5;
    constexpr float TEMPERATURE_REPORT_DELTA_C = 1.0F;
    constexpr unsigned long TEMPERATURE_MIN_REPORT_GAP_MS = 15000;
    constexpr uint8_t TEMPERATURE_FAULT_AFTER_FAILURES = 3;       // unreadable reads in a row before FAULT TEMP_SENSOR_ERROR
    constexpr unsigned long DS18B20_CONVERSION_TIME_MS = 750;

    constexpr unsigned long WIFI_RETRY_INTERVAL_MS = 20000;
    constexpr unsigned long MQTT_RETRY_INTERVAL_MS = 5000;
    constexpr unsigned long MQTT_HEARTBEAT_INTERVAL_MS = 30000;
    constexpr uint16_t MQTT_BUFFER_SIZE = 1024;
    constexpr uint16_t MQTT_KEEP_ALIVE_SECONDS = 30;
    constexpr char MQTT_TOPIC_ROOT[] = "vending";

    constexpr unsigned long SERIAL_BAUD = 115200;

    constexpr char WIFI_SSID[] = APP_WIFI_SSID;
    constexpr char WIFI_PASSWORD[] = APP_WIFI_PASSWORD;
    constexpr char MQTT_HOST[] = APP_MQTT_HOST;
    constexpr uint16_t MQTT_PORT = APP_MQTT_PORT;
    constexpr bool MQTT_TLS = APP_MQTT_TLS;
    // TLS checks the certificate dates, so the clock is set over NTP (UTC) before the first TLS connect.
    constexpr char NTP_SERVER_1[] = "pool.ntp.org";
    constexpr char NTP_SERVER_2[] = "time.google.com";
    constexpr time_t NTP_VALID_AFTER = 1704067200; // 2024-01-01: an earlier clock means "not synced yet"
    // A connect attempt blocks loop(): keep it short, and never start one while a gate is moving (main.cpp).
    constexpr uint32_t MQTT_TLS_HANDSHAKE_TIMEOUT_S = 6;
    constexpr uint16_t MQTT_SOCKET_TIMEOUT_S = 6;
    constexpr char MACHINE_CODE[] = APP_MACHINE_CODE;
    constexpr char MQTT_PASSWORD[] = APP_MQTT_PASSWORD;

    // Staff portal (services/WifiPortal): an access point plus a web page where staff set the Wi-Fi and the machine identity (issue #181).
    // Always built in. The access point password is the same on every board and public to anyone who can read this repository: while the
    // portal is open, whoever knows it and stands near the machine can change these settings. Saved passwords are never shown.
    constexpr char PORTAL_PASSWORD[] = "Aa12345678@";
    static_assert(sizeof(PORTAL_PASSWORD) > 8 && sizeof(PORTAL_PASSWORD) <= 64, "WPA2 needs 8..63 characters");
    constexpr unsigned long PORTAL_AUTO_OPEN_AFTER_MS = 180000UL;    // Wi-Fi not reached for 3 minutes: open the portal
    constexpr unsigned long PORTAL_IDLE_CLOSE_MS = 600000UL;         // no page opened for 10 minutes: close it
    constexpr unsigned long PORTAL_BUTTON_HOLD_MS = 3000UL;          // hold BOOT (GPIO0, SW2) this long to open it
    constexpr unsigned long FACTORY_RESET_HOLD_MS = 10000UL;         // keep holding BOOT this long: forget the Wi-Fi and the machine identity
    constexpr unsigned long PORTAL_CONNECT_TEST_MS = 20000UL;        // "Kiểm tra" on a board without network: time to join the Wi-Fi
    constexpr unsigned long MQTT_TEST_TIMEOUT_MS = 15000UL;          // "Kiểm tra": time to log in to the broker
    constexpr unsigned long PORTAL_REBOOT_DELAY_MS = 3000UL;         // the phone still reads "Đã lưu" before the access point disappears
}
