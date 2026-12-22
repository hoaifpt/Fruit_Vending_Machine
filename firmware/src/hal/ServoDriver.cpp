
#include "ServoDriver.h"

#include "app_config.h"
#include "pin_config.h"
#include "utils/Logger.h"

namespace
{
    constexpr uint32_t PWM_FREQUENCY_HZ = 50;
    constexpr uint8_t PWM_BITS = 14;
    constexpr uint32_t PWM_PERIOD_US = 1000000UL / PWM_FREQUENCY_HZ;
    constexpr uint32_t PWM_MAX_DUTY = (1UL << PWM_BITS) - 1UL;

    uint32_t dutyFor(int pulseUs)
    {
        return static_cast<uint32_t>((static_cast<uint64_t>(pulseUs) * PWM_MAX_DUTY) / PWM_PERIOD_US);
    }

    // Servo n always uses LEDC channel n-1, so no two servos ever share an output. platformio.ini does not pin the platform:
    // Arduino-ESP32 2.x has ledcSetup/ledcAttachPin and writes by channel, 3.x has ledcAttachChannel and writes by pin.
    bool attachChannel(uint8_t pin, uint8_t channel)
    {
#if ESP_ARDUINO_VERSION_MAJOR >= 3
        return ledcAttachChannel(pin, PWM_FREQUENCY_HZ, PWM_BITS, channel);
#else
        const double configuredFrequency = ledcSetup(channel, PWM_FREQUENCY_HZ, PWM_BITS);
        ledcAttachPin(pin, channel);
        return configuredFrequency != 0;
#endif
    }

    void writeDuty(uint8_t pin, uint8_t channel, uint32_t duty)
    {
#if ESP_ARDUINO_VERSION_MAJOR >= 3
        (void)channel;
        ledcWrite(pin, duty);
#else
        (void)pin;
        ledcWrite(channel, duty);
#endif
    }
}

bool ServoDriver::begin(
    uint8_t pin1,
    uint8_t pin2,
    uint8_t pin3,
    uint8_t pin4)
{
    const uint8_t wanted[SERVO_COUNT] = {pin1, pin2, pin3, pin4};
    for (uint8_t i = 0; i < SERVO_COUNT; i++)
    {
        if (wanted[i] == PinConfig::UNSET)
        {
            Logger::warn("Servo %u has no pin in include/pin_config.h; servos stay off", static_cast<unsigned>(i + 1));
            initialized = false;
            return false;
        }
    }
    initialized = true;
    for (uint8_t i = 0; i < SERVO_COUNT; i++)
    {
        pins[i] = wanted[i];
        if (!attachChannel(pins[i], i))
        {
            Logger::warn("Servo %u: PWM on GPIO %u failed", static_cast<unsigned>(i + 1), static_cast<unsigned>(pins[i]));
            attached[i] = false;
        }
        else attached[i] = true;
        initialized = initialized && attached[i];
    }

    stopAll();
    if (initialized)
    {
        Logger::info("Servos on GPIO %u, %u, %u, %u (LEDC channels 0-3, 50 Hz)", pins[0], pins[1], pins[2], pins[3]);
    }
    return initialized;
}

void ServoDriver::writeMask(uint8_t servoMask, int pulseUs)
{
    for (uint8_t i = 0; i < SERVO_COUNT; i++)
    {
        if ((servoMask & (1u << i)) && initialized && attached[i])
        {
            writeDuty(pins[i], i, dutyFor(pulseUs));
        }
    }
}

// Open/close with the direction set per servo by AppConfig::SERVO_REVERSE_MASK: a reversed servo gets the pulse mirrored
// around SERVO_STOP_US (2000 us -> 1000 us and back), so it turns the other way for the same time.
void ServoDriver::writeGateMask(uint8_t servoMask, int pulseUs)
{
    const int mirroredUs = 2 * AppConfig::SERVO_STOP_US - pulseUs;
    writeMask(servoMask & static_cast<uint8_t>(~AppConfig::SERVO_REVERSE_MASK), pulseUs);
    writeMask(servoMask & AppConfig::SERVO_REVERSE_MASK, mirroredUs);
}

void ServoDriver::openGate(uint8_t servoMask)
{
    writeGateMask(servoMask, AppConfig::SERVO_OPEN_US);
}

void ServoDriver::closeGate(uint8_t servoMask)
{
    writeGateMask(servoMask, AppConfig::SERVO_CLOSE_US);
}

bool ServoDriver::writePulse(uint8_t servoNumber, int pulseUs)
{
    if (servoNumber < 1 || servoNumber > SERVO_COUNT ||
        pulseUs < AppConfig::SERVO_MIN_US || pulseUs > AppConfig::SERVO_MAX_US)
    {
        return false;
    }
    writeMask(static_cast<uint8_t>(1u << (servoNumber - 1)), pulseUs);
    return true;
}

void ServoDriver::stopAll()
{
    for (uint8_t i = 0; i < SERVO_COUNT; i++)
    {
        if (attached[i])
        {
            writeDuty(pins[i], i, dutyFor(AppConfig::SERVO_STOP_US));
        }
    }
}
