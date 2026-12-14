#pragma once

#include <stddef.h>
#include <stdint.h>
#include <string.h>

// Checks for the Wi-Fi settings typed in the staff portal. Pure logic (unit-tested on a PC, tests/host).
namespace WifiCredentialRules
{
    constexpr size_t SSID_MAX = 32;
    constexpr size_t PASSWORD_MIN = 8;
    constexpr size_t PASSWORD_MAX = 63;

    enum class Result : unsigned char { OK, SSID_EMPTY, SSID_TOO_LONG, PASSWORD_TOO_SHORT, PASSWORD_TOO_LONG, BAD_CHARACTER };

    // An empty password means an open network (allowed); otherwise WPA2 needs 8..63 characters.
    inline Result check(const char *ssid, const char *password)
    {
        const size_t s = ssid ? strlen(ssid) : 0;
        const size_t p = password ? strlen(password) : 0;
        if (s == 0) return Result::SSID_EMPTY;
        if (s > SSID_MAX) return Result::SSID_TOO_LONG;
        if (p != 0 && p < PASSWORD_MIN) return Result::PASSWORD_TOO_SHORT;
        if (p > PASSWORD_MAX) return Result::PASSWORD_TOO_LONG;
        for (size_t i = 0; i < s; ++i)
            if (static_cast<unsigned char>(ssid[i]) < 0x20 || ssid[i] == 0x7F) return Result::BAD_CHARACTER;
        for (size_t i = 0; i < p; ++i)
            if (static_cast<unsigned char>(password[i]) < 0x20 || password[i] == 0x7F) return Result::BAD_CHARACTER;
        return Result::OK;
    }

    // 32-bit FNV-1a of the build-time Wi-Fi (ssid, NUL, password). Saved next to the credentials staff typed in the portal: when a new
    // firmware is built with a different firmware/.env Wi-Fi, the fingerprint no longer matches and the .env value wins again.
    inline uint32_t fingerprint(const char *ssid, const char *password)
    {
        uint32_t h = 2166136261u;
        auto mix = [&h](unsigned char c) { h ^= c; h *= 16777619u; };
        for (size_t i = 0; ssid && ssid[i]; ++i) mix(static_cast<unsigned char>(ssid[i]));
        mix(0);
        for (size_t i = 0; password && password[i]; ++i) mix(static_cast<unsigned char>(password[i]));
        return h;
    }

    // Writes `in` as the inside of a JSON string into `out` (quotes, backslash and control characters escaped); false if it does not fit.
    inline bool jsonEscape(const char *in, char *out, size_t outSize)
    {
        size_t o = 0;
        for (size_t i = 0; in && in[i]; ++i)
        {
            const unsigned char c = static_cast<unsigned char>(in[i]);
            const char *rep = nullptr;
            char buf[7];
            if (c == '"') rep = "\\\"";
            else if (c == '\\') rep = "\\\\";
            else if (c < 0x20)
            {
                static const char hex[] = "0123456789abcdef";
                buf[0] = '\\'; buf[1] = 'u'; buf[2] = '0'; buf[3] = '0'; buf[4] = hex[c >> 4]; buf[5] = hex[c & 15]; buf[6] = 0;
                rep = buf;
            }
            if (rep)
            {
                const size_t n = strlen(rep);
                if (o + n >= outSize) return false;
                memcpy(out + o, rep, n);
                o += n;
            }
            else
            {
                if (o + 1 >= outSize) return false;
                out[o++] = static_cast<char>(c);
            }
        }
        if (o >= outSize) return false;
        out[o] = '\0';
        return true;
    }
}
