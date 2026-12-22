#pragma once

#include <Preferences.h>

// The NVS partition "fvm_sec" (partitions_fvm.csv), encrypted with keys this board generated itself and keeps in "nvs_keys".
// With flash encryption on (firmware/README.md) the keys are encrypted too; without it the values are still not readable as text in a
// flash dump, but someone who also reads nvs_keys can decrypt them. A board without these partitions (ESP32 DevKit) uses plain NVS.
namespace SecureStore
{
    // Once in setup(), before anything opens a namespace and before Wi-Fi is configured.
    void begin();
    // True when values are stored encrypted.
    bool encrypted();
    // True when the partition exists but could not be opened: nothing may be saved (never fall back to plain text silently).
    bool failed();
    bool open(Preferences &prefs, const char *name, bool readOnly);
}
