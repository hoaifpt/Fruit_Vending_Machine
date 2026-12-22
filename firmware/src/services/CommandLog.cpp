#include "CommandLog.h"

#include <Preferences.h>

#include "utils/Logger.h"

namespace
{
    constexpr char NAMESPACE[] = "fvm_cmd";
    constexpr char KEY[] = "journal";
}

void CommandLog::begin()
{
    Preferences prefs;
    if (!prefs.begin(NAMESPACE, true))
    {
        return; // nothing stored yet
    }
    static CommandJournal::Data stored;
    const size_t size = prefs.getBytes(KEY, &stored, sizeof(stored));
    prefs.end();
    if (size != 0 && !journal.restore(&stored, size))
    {
        Logger::warn("Stored command journal is unreadable (%u bytes); starting empty", static_cast<unsigned>(size));
    }
}

bool CommandLog::commit()
{
    Preferences prefs;
    bool ok = prefs.begin(NAMESPACE, false);
    if (ok)
    {
        ok = prefs.putBytes(KEY, &journal.data(), sizeof(CommandJournal::Data)) == sizeof(CommandJournal::Data);
        prefs.end();
    }
    if (!ok)
    {
        Logger::error("NVS", "Command journal not saved: a reboot now would forget the running command");
    }
    return ok;
}
