#pragma once

#include <Arduino.h>

// Up to four continuous-rotation servos. A gate is a bit mask of servo numbers (bit 0 = servo 1), see AppConfig.
// A pulse of SERVO_STOP_US stops a servo; open/close turn it one way or the other until stopAll().
// Driven directly by LEDC: 50 Hz, 14-bit, one fixed channel per servo (servo n = channel n-1). The ESP32Servo library is not
// used: on the ESP32-S3 it mixed LEDC and MCPWM outputs and one pulse moved two servos at once (FV-CTRL Rev-S3, 2026-12-05).
class ServoDriver
{
public:
    static constexpr uint8_t SERVO_COUNT = 4;

    bool begin(uint8_t pin1, uint8_t pin2, uint8_t pin3, uint8_t pin4);
    bool isReady() const { return initialized; }

    void openGate(uint8_t servoMask);
    void closeGate(uint8_t servoMask);

    // Calibration: raw pulse on one servo (number 1..4). Returns false for an invalid number or pulse.
    bool writePulse(uint8_t servoNumber, int pulseUs);

    void stopAll();
    // Bit n-1 set = servo n is turning (any pulse other than stop since the last stopAll()).
    uint8_t movingMask() const { return moving; }

private:
    uint8_t pins[SERVO_COUNT] = {};
    bool attached[SERVO_COUNT] = {};
    bool initialized = false;
    uint8_t moving = 0;

    void writeMask(uint8_t servoMask, int pulseUs);
};
