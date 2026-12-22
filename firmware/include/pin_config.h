#pragma once

#include <Arduino.h>

namespace PinConfig
{
    // A pin not wired / not known yet: the driver stays off and logs it (no GPIO is driven).
    constexpr uint8_t UNSET = 0xFF;
    // BOOT button (SW2, GPIO0) on every ESP32/ESP32-S3 board: hold it 3 s while running to open the staff Wi-Fi portal.
    constexpr uint8_t BOOT_BUTTON = 0;

#if defined(CONFIG_IDF_TARGET_ESP32S3)
    // ESP32-S3 PCB: set each pin from the PCB schematic before using the servos / sensors. Unknown pins stay UNSET so no GPIO of
    // the board is driven by mistake. Never use GPIO 19 / 20 (the chip's USB D- / D+: Serial log and flashing) or 26..37 (flash /
    // PSRAM on modules with octal PSRAM); GPIO 0, 3, 45, 46 are strapping pins.
    // FV-CTRL: J5 S1_TOP, J6 S1_BOT, J7 S2_TOP, J8 S2_BOT (silkscreen and FV-CTRL_RevA.kicad_pcb). TOP = upper gate, BOT = lower
    // gate. Rev A (ESP32): IO16, IO17, IO18, IO19; Rev-S3 keeps 16 / 17 / 18 and moves S2_BOT to GPIO 14 (GPIO 19 is USB on the S3).
    // S2 headers are powered by +6V_B through PTC fuse F3 (S1: +6V_A through F2).
    constexpr uint8_t SERVO_1 = 17; // J6 S1_BOT: column A (1) lower gate
    constexpr uint8_t SERVO_2 = 16; // J5 S1_TOP: column A (1) upper gate
    constexpr uint8_t SERVO_3 = 14; // J8 S2_BOT: column B (2) lower gate
    constexpr uint8_t SERVO_4 = 18; // J7 S2_TOP: column B (2) upper gate
    // J11/J12 DROP inputs (bowl contact switches). After the on-board 1k/2k divider the line idles at 0 V: the contact is wired
    // +5 V (pin 1) -> NO -> SENSE (pin 3) and is active HIGH (AppConfig::DROP_ACTIVE_LEVEL). GPIO21 is their shared ultrasonic TRIG
    // and is deliberately not used by the production firmware: it cannot identify which column received an echo.
    // Swapped on 2026-12-22: on this machine the switch under column A is wired to J12 (GPIO5), the one under column B to J11 (GPIO4).
    constexpr uint8_t DROP_SENSOR_A = 5;
    constexpr uint8_t DROP_SENSOR_B = 4;
    // J10 limit inputs (GPIO6..9, active LOW: NO contact to GND, internal pull-up). This machine has no gate limit switches built:
    // the only contacts are the two bowl switches on J11/J12. Set the pins below (6, 7, 8, 9) when limit switches are fitted.
    constexpr uint8_t LIMIT_A_TOP = UNSET;
    constexpr uint8_t LIMIT_A_BOTTOM = UNSET;
    constexpr uint8_t LIMIT_B_TOP = UNSET;
    constexpr uint8_t LIMIT_B_BOTTOM = UNSET;
    // J9 SDA has the fitted 4.7k pull-up and is used as a 1-Wire bus for exactly one DS18B20. Do not use J9 I2C simultaneously.
    constexpr uint8_t TEMPERATURE_SENSOR = 1;
#else
    // ESP32 DevKit wiring (firmware/README.md "Wiring").
    constexpr uint8_t SERVO_1 = 18;
    constexpr uint8_t SERVO_2 = 19;
    constexpr uint8_t SERVO_3 = 21;
    constexpr uint8_t SERVO_4 = 22;
    constexpr uint8_t DROP_SENSOR_A = 23;
    constexpr uint8_t DROP_SENSOR_B = UNSET;
    constexpr uint8_t LIMIT_A_TOP = UNSET;
    constexpr uint8_t LIMIT_A_BOTTOM = UNSET;
    constexpr uint8_t LIMIT_B_TOP = UNSET;
    constexpr uint8_t LIMIT_B_BOTTOM = UNSET;
    constexpr uint8_t TEMPERATURE_SENSOR = 4;
#endif
}
