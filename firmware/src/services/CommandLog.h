#pragma once

#include "utils/CommandJournal.h"

// CommandJournal kept in NVS. Change `journal`, then commit().
class CommandLog
{
public:
    CommandJournal journal;

    void begin();
    // false (and logged) when NVS refused the write: the command memory then only lasts until the next reboot.
    bool commit();
};
