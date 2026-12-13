package com.fruitmachine.backend.workorder.task.service;

import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.maintenance.enums.MaintenanceReason;
import com.fruitmachine.backend.workorder.task.entity.WorkOrderTask;
import com.fruitmachine.backend.workorder.task.repository.WorkOrderTaskRepository.SlotCounts;

/** Issues #93, #118: when a task is met by itself, and how many bowls it still has in the column. */
final class TaskConditions {
    private TaskConditions() {
    }

    /** @param refilled every restock line of the work order on the slot is loaded as planned */
    static boolean met(WorkOrderTask task, SlotCounts counts, MachineSlot slot, boolean refilled) {
        return switch (task.getType()) {
            case REFILL -> refilled && !slot.isUpperOpen();
            case REMOVE -> {
                if (task.getReasonHint() == null) yield counts.getPhysical() == 0 && !slot.anyGateOpen();
                yield switch (task.getReasonHint()) {
                    case EXPIRED -> counts.getExpired() == 0;
                    case BATCH_BLOCKED -> counts.getBlocked() == 0;
                    default -> false;
                };
            }
            case CLEAR_JAM -> counts.getJammed() == 0 && (slot.isHeadReady() || counts.getPhysical() == 0);
            default -> false;
        };
    }

    /** null when only the Staff can tell (REFILL, damaged bowls, old types). */
    static Long remaining(WorkOrderTask task, SlotCounts counts) {
        return switch (task.getType()) {
            case REMOVE -> task.getReasonHint() == null ? Long.valueOf(counts.getPhysical()) : task.getReasonHint() == MaintenanceReason.EXPIRED
                    ? Long.valueOf(counts.getExpired()) : task.getReasonHint() == MaintenanceReason.BATCH_BLOCKED ? Long.valueOf(counts.getBlocked()) : null;
            case CLEAR_JAM -> counts.getJammed();
            default -> null;
        };
    }
}
