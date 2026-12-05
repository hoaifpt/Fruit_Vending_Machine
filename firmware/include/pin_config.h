#pragma once

#include <Arduino.h>

namespace PinConfig
{
    // A pin not wired / not known yet: the driver stays off and logs it (no GPIO is driven).
    constexpr uint8_t UNSET = 0xFF;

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
    // Not supported yet on this PCB: drop sensors J11 / J12 (SENSE GPIO 4 / 5, shared TRIG GPIO 21), limit switches J10 (GPIO 6..9),
    // SHT4x on I2C (SDA 1, SCL 2, 0x44). The single active-LOW bowl sensor and the DS18B20 of the DevKit wiring do not exist here.
    constexpr uint8_t SENSOR = UNSET;
    constexpr uint8_t TEMPERATURE_SENSOR = UNSET;
#else
    // ESP32 DevKit wiring (firmware/README.md "Wiring").
    constexpr uint8_t SERVO_1 = 18;
    constexpr uint8_t SERVO_2 = 19;
    constexpr uint8_t SERVO_3 = 21;
    constexpr uint8_t SERVO_4 = 22;
    constexpr uint8_t SENSOR = 23;
    constexpr uint8_t TEMPERATURE_SENSOR = 4;
#endif
}
