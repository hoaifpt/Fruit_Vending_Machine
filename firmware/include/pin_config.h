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
    // Limit switches (J10, to GND, internal pull-up, 0 = pressed), in servo order: LIMIT1_BOT GPIO 7, LIMIT1_TOP GPIO 6,
    // LIMIT2_BOT GPIO 9, LIMIT2_TOP GPIO 8. The BOT switch of a column is pressed by the falling bowl (dispense confirmation).
    constexpr uint8_t LIMIT_1 = 7; // servo 1, J6 column A lower gate
    constexpr uint8_t LIMIT_2 = 6; // servo 2, J5 column A upper gate
    constexpr uint8_t LIMIT_3 = 9; // servo 3, J8 column B lower gate
    constexpr uint8_t LIMIT_4 = 8; // servo 4, J7 column B upper gate
    // DS18B20 on J9 pin 2 (1-Wire, 4.7 kOhm pull-up to 3V3); J9 pin 3 (SCL) unused. Temperature only.
    constexpr uint8_t TEMPERATURE_SENSOR = 1;
    // Not supported yet: drop sensors J11 / J12 (SENSE GPIO 4 / 5, shared TRIG GPIO 21). The single active-LOW bowl sensor of the
    // DevKit wiring does not exist on this PCB.
    constexpr uint8_t SENSOR = UNSET;
#else
    // ESP32 DevKit wiring (firmware/README.md "Wiring").
    constexpr uint8_t SERVO_1 = 18;
    constexpr uint8_t SERVO_2 = 19;
    constexpr uint8_t SERVO_3 = 21;
    constexpr uint8_t SERVO_4 = 22;
    constexpr uint8_t SENSOR = 23;
    constexpr uint8_t TEMPERATURE_SENSOR = 4;
    // FV-CTRL Rev A: limit switches LS1..LS4 not populated.
    constexpr uint8_t LIMIT_1 = UNSET;
    constexpr uint8_t LIMIT_2 = UNSET;
    constexpr uint8_t LIMIT_3 = UNSET;
    constexpr uint8_t LIMIT_4 = UNSET;
#endif
}
