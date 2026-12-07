package com.fruitmachine.backend.workorder.task.service;

import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType;
import com.fruitmachine.backend.workorder.task.repository.WorkOrderTaskRepository.SlotCounts;

/** Issue #93 §1: when a task is met, and how many in-scope bowls remain. */
final class TaskConditions {
    private TaskConditions() {
    }

    /** Met automatically: REMOVE_EXPIRED no expired bowl, REMOVE_JAMMED no DISPENSE_FAILED bowl, EMPTY_COLUMN empty and closed. */
    static boolean met(WorkOrderTaskType type, SlotCounts counts, MachineSlot slot) {
        return switch (type) {
            case REMOVE_EXPIRED -> counts.getExpired() == 0;
            case REMOVE_JAMMED -> counts.getJammed() == 0;
            case EMPTY_COLUMN -> counts.getPhysical() == 0 && !slot.isColumnOpen();
            case REMOVE_DAMAGED, GATE_SERVICE -> false;
        };
    }

    /** Bowls still in scope; null when the scope is not countable (REMOVE_DAMAGED, GATE_SERVICE). */
    static Long remaining(WorkOrderTaskType type, SlotCounts counts) {
        return switch (type) {
            case REMOVE_EXPIRED -> counts.getExpired();
            case REMOVE_JAMMED -> counts.getJammed();
            case EMPTY_COLUMN -> counts.getPhysical();
            case REMOVE_DAMAGED, GATE_SERVICE -> null;
        };
    }
}
