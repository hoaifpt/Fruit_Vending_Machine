package com.fruitmachine.backend.workorder.task.service;

import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.maintenance.enums.MaintenanceReason;
import com.fruitmachine.backend.workorder.task.entity.WorkOrderTask;
import com.fruitmachine.backend.workorder.task.repository.WorkOrderTaskRepository.SlotCounts;

/** Issues #93, #118, #125: the tasks that finish by themselves, and how many bowls a task still has in the column. */
final class TaskConditions {
    private TaskConditions() {
    }

    /**
     * Only REFILL (its restock lines loaded) and REMOVE_JAMMED (no jammed bowl and one in the selling position) finish by themselves; the
     * result tasks finish through their result, GATE_SERVICE by hand.
     *
     * @param refilled every restock line of the work order on the slot is loaded as planned
     */
    static boolean met(WorkOrderTask task, SlotCounts counts, MachineSlot slot, boolean refilled) {
        return switch (task.getType()) {
            case REFILL -> refilled && !slot.isUpperOpen();
            case REMOVE_JAMMED -> counts.getJammed() == 0 && (slot.isHeadReady() || counts.getPhysical() == 0);
            default -> false;
        };
    }

    /** null when only the Staff can tell (REFILL, damaged bowls, GATE_SERVICE). */
    static Long remaining(WorkOrderTask task, SlotCounts counts) {
        return switch (task.getType()) {
            case REMOVE_EXPIRED -> counts.getExpired();
            case REMOVE_DAMAGED -> task.getReasonHint() == MaintenanceReason.BATCH_BLOCKED ? Long.valueOf(counts.getBlocked()) : null;
            case EMPTY_COLUMN -> counts.getPhysical();
            case REMOVE_JAMMED -> counts.getJammed();
            default -> null;
        };
    }
}
