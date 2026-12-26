#pragma once

#include <stddef.h>
#include <string.h>

// Last line of defence for the Serial log (issue #181): the value of any field whose name contains "password" is replaced by ***,
// e.g. password=abc, mqttPassword: abc, "password":"abc". Nothing should log one; "set", "missing" and "none" stay readable.
// Pure logic (unit-tested on a PC, tests/host).
namespace LogMask
{
    inline char lower(char c) { return c >= 'A' && c <= 'Z' ? static_cast<char>(c - 'A' + 'a') : c; }

    inline bool startsWith(const char *text, const char *word)
    {
        for (; *word; ++text, ++word)
            if (lower(*text) != *word) return false;
        return true;
    }

    inline bool harmless(const char *value, size_t length)
    {
        static const char *const words[] = {"set", "missing", "none"};
        for (const char *word : words)
            if (length == strlen(word) && startsWith(value, word)) return true;
        return false;
    }

    inline void maskPasswords(char *line)
    {
        for (char *p = line; *p; ++p)
        {
            if (!startsWith(p, "password")) continue;
            char *q = p + 8;
            while ((*q >= 'a' && *q <= 'z') || (*q >= 'A' && *q <= 'Z') || *q == '_') ++q; // passwordHash=
            if (*q == '"') ++q;
            while (*q == ' ') ++q;
            if (*q != '=' && *q != ':') continue;
            ++q;
            while (*q == ' ') ++q;
            const char quote = *q == '"' || *q == '\'' ? *q++ : '\0';
            char *end = q;
            // An unquoted value may hold spaces, so it runs to a comma or the end of the line.
            while (*end && (quote ? *end != quote : *end != ',')) end += (quote && *end == '\\' && end[1]) ? 2 : 1;
            const size_t length = static_cast<size_t>(end - q);
            if (length != 0 && !harmless(q, length))
            {
                const size_t stars = length < 3 ? length : 3;
                memset(q, '*', stars);
                memmove(q + stars, end, strlen(end) + 1);
                end = q + stars;
            }
            p = end;
            if (!*p) break;
        }
    }
}
