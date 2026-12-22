#pragma once

#include <stddef.h>
#include <stdint.h>
#include <string.h>

// What the staff portal accepts as machine identity (issue #181). Pure logic (unit-tested on a PC, tests/host): no NVS, no network.
namespace ProvisioningRules
{
    constexpr size_t CODE_MAX = 64;
    constexpr size_t MQTT_PASSWORD_MAX = 64; // no minimum: the broker decides which password is right
    constexpr size_t HOST_MAX = 64;
    constexpr size_t SSID_MAX = 32;
    constexpr size_t PORTAL_PASSWORD_LENGTH = 10;

    struct Identity
    {
        char machineCode[CODE_MAX + 1] = {};
        char mqttPassword[MQTT_PASSWORD_MAX + 1] = {};
        char host[HOST_MAX + 1] = {};
        uint16_t port = 8883;
        bool tls = true;

        // Enough to log in to a broker as a machine.
        bool provisioned() const { return machineCode[0] != '\0' && mqttPassword[0] != '\0'; }
        bool sameBroker(const Identity &o) const { return port == o.port && tls == o.tls && strcmp(host, o.host) == 0; }
    };

    // The form as typed. An empty field keeps the running value.
    struct Form
    {
        const char *machineCode = "";
        const char *mqttPassword = "";
        const char *host = "";
        const char *port = "";
        const char *tls = ""; // "1", "0" or empty
    };

    enum class Result : uint8_t
    {
        OK,
        READ_ONLY,             // opened only because the Wi-Fi is lost: the identity cannot be changed
        CODE_EMPTY,
        CODE_INVALID,
        PASSWORD_EMPTY,
        PASSWORD_INVALID,
        HOST_EMPTY,
        HOST_INVALID,
        PORT_INVALID,
        TLS_NEEDS_NAME,        // the certificate is checked against the host name, so an IP can never work
        PASSWORD_NEEDED        // another machine code or broker: the saved password belongs to the old account
    };

    // Trims spaces and upper-cases; false when it is not ^[A-Z0-9_-]{1,64}$.
    inline bool normalizeCode(const char *in, char (&out)[CODE_MAX + 1])
    {
        memset(out, 0, sizeof(out));
        while (*in == ' ') ++in;
        size_t n = strlen(in);
        while (n > 0 && in[n - 1] == ' ') --n;
        if (n == 0 || n > CODE_MAX) return false;
        for (size_t i = 0; i < n; ++i)
        {
            char c = in[i];
            if (c >= 'a' && c <= 'z') c = static_cast<char>(c - 'a' + 'A');
            if (!((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-'))
            {
                memset(out, 0, sizeof(out));
                return false;
            }
            out[i] = c;
        }
        return true;
    }

    inline bool validMqttPassword(const char *p)
    {
        const size_t n = strlen(p);
        if (n == 0 || n > MQTT_PASSWORD_MAX) return false;
        for (size_t i = 0; i < n; ++i)
            if (static_cast<unsigned char>(p[i]) < 0x20 || p[i] == 0x7F) return false;
        return true;
    }

    inline bool validHost(const char *h)
    {
        const size_t n = strlen(h);
        if (n == 0 || n > HOST_MAX || h[0] == '.' || h[0] == '-') return false;
        for (size_t i = 0; i < n; ++i)
        {
            const char c = h[i];
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' || c == '-')) return false;
        }
        return true;
    }

    inline bool ipLiteral(const char *h)
    {
        bool digit = false;
        for (; *h; ++h)
        {
            if (*h >= '0' && *h <= '9') digit = true;
            else if (*h != '.') return false;
        }
        return digit;
    }

    // 1..65535, digits only.
    inline bool parsePort(const char *text, uint16_t &out)
    {
        uint32_t v = 0;
        size_t n = 0;
        for (; text[n]; ++n)
        {
            if (text[n] < '0' || text[n] > '9' || n >= 5) return false;
            v = v * 10 + static_cast<uint32_t>(text[n] - '0');
        }
        if (n == 0 || v == 0 || v > 65535) return false;
        out = static_cast<uint16_t>(v);
        return true;
    }

    // The identity the form asks for, to test or to save. `out` is only meaningful on OK; `changed` says whether it differs from `running`.
    inline Result resolve(const Identity &running, bool fullAccess, const Form &form, Identity &out, bool &changed)
    {
        out = running;
        changed = false;
        if (form.machineCode[0] != '\0' && !normalizeCode(form.machineCode, out.machineCode)) return Result::CODE_INVALID;
        if (out.machineCode[0] == '\0') return Result::CODE_EMPTY;
        if (form.mqttPassword[0] != '\0')
        {
            if (!validMqttPassword(form.mqttPassword)) return Result::PASSWORD_INVALID;
            memset(out.mqttPassword, 0, sizeof(out.mqttPassword));
            memcpy(out.mqttPassword, form.mqttPassword, strlen(form.mqttPassword));
        }
        if (out.mqttPassword[0] == '\0') return Result::PASSWORD_EMPTY;
        if (form.host[0] != '\0')
        {
            if (!validHost(form.host)) return Result::HOST_INVALID;
            memset(out.host, 0, sizeof(out.host));
            memcpy(out.host, form.host, strlen(form.host));
        }
        if (out.host[0] == '\0') return Result::HOST_EMPTY;
        if (form.port[0] != '\0' && !parsePort(form.port, out.port)) return Result::PORT_INVALID;
        if (form.tls[0] != '\0') out.tls = form.tls[0] == '1';
        if (out.tls && ipLiteral(out.host)) return Result::TLS_NEEDS_NAME;

        const bool moved = strcmp(out.machineCode, running.machineCode) != 0 || !out.sameBroker(running);
        changed = moved || strcmp(out.mqttPassword, running.mqttPassword) != 0;
        if (!running.provisioned()) return Result::OK;
        if (changed && !fullAccess) return Result::READ_ONLY;
        // Also keeps the saved password from being sent to another broker.
        if (moved && form.mqttPassword[0] == '\0') return Result::PASSWORD_NEEDED;
        return Result::OK;
    }

    // "FreshVend-<machine code>", or the board id while there is no code; cut to the 32 bytes an access point name may have.
    inline void accessPointName(const char *machineCode, const char *boardId, char (&out)[SSID_MAX + 1])
    {
        static const char prefix[] = "FreshVend-";
        memset(out, 0, sizeof(out));
        memcpy(out, prefix, sizeof(prefix) - 1);
        const char *id = machineCode[0] != '\0' ? machineCode : boardId;
        const size_t room = SSID_MAX - (sizeof(prefix) - 1), n = strlen(id);
        memcpy(out + sizeof(prefix) - 1, id, n < room ? n : room);
    }

    // 10 characters without look-alikes (0/o, 1/l/i), every one equally likely: random bytes that would favour some are drawn again.
    inline void makePortalPassword(uint32_t (*random32)(), char (&out)[PORTAL_PASSWORD_LENGTH + 1])
    {
        static const char alphabet[] = "23456789abcdefghjkmnpqrstuvwxyz";
        constexpr unsigned count = sizeof(alphabet) - 1;
        for (size_t i = 0; i < PORTAL_PASSWORD_LENGTH;)
        {
            const unsigned byte = random32() & 0xFFu;
            if (byte < 256u - 256u % count) out[i++] = alphabet[byte % count];
        }
        out[PORTAL_PASSWORD_LENGTH] = '\0';
    }
}
