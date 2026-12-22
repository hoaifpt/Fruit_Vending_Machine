#include "SecureStore.h"

#include <WiFi.h>
#include <esp_partition.h>
#include <nvs_flash.h>

#include <cstring>

#include "utils/Logger.h"

namespace
{
    constexpr char STORE[] = "fvm_sec";
    bool ready = false;
    bool broken = false;

    bool erase(const esp_partition_t *partition)
    {
        return esp_partition_erase_range(partition, 0, partition->size) == ESP_OK;
    }
}

void SecureStore::begin()
{
    const esp_partition_t *keys = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_DATA_NVS_KEYS, nullptr);
    const esp_partition_t *store = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_DATA_NVS, STORE);
    if (keys == nullptr || store == nullptr)
    {
        Logger::warn("No encrypted settings partition on this board: settings are kept in plain NVS (development only)");
        return;
    }
    nvs_sec_cfg_t cfg;
    esp_err_t err = nvs_flash_read_security_cfg(keys, &cfg);
    if (err == ESP_ERR_NVS_KEYS_NOT_INITIALIZED || err == ESP_ERR_NVS_CORRUPT_KEY_PART)
    {
        // First boot (or a key page cut by a power loss while it was written). Values under lost keys can never be read again.
        if (err == ESP_ERR_NVS_CORRUPT_KEY_PART)
        {
            Logger::error("SECURE_STORE", "The settings keys are damaged: making new ones, this board must be provisioned again");
        }
        WiFi.mode(WIFI_STA); // esp_random() is only a true random source while the radio runs
        err = erase(keys) && erase(store) ? nvs_flash_generate_keys(keys, &cfg) : ESP_FAIL;
    }
    if (err == ESP_OK)
    {
        err = nvs_flash_secure_init_partition(STORE, &cfg);
        if (err == ESP_ERR_NVS_NO_FREE_PAGES || err == ESP_ERR_NVS_NEW_VERSION_FOUND)
        {
            err = erase(store) ? nvs_flash_secure_init_partition(STORE, &cfg) : ESP_FAIL;
        }
    }
    memset(&cfg, 0, sizeof(cfg));
    ready = err == ESP_OK;
    broken = !ready;
    if (broken)
    {
        Logger::error("SECURE_STORE", "Encrypted settings cannot be opened (%s): nothing can be saved on this board", esp_err_to_name(err));
    }
}

bool SecureStore::encrypted() { return ready; }
bool SecureStore::failed() { return broken; }

bool SecureStore::open(Preferences &prefs, const char *name, bool readOnly)
{
    // Preferences only looks the partition up: it is already initialised, with its keys.
    return !broken && prefs.begin(name, readOnly, ready ? STORE : nullptr);
}
