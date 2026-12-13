package com.fruitmachine.backend.workorder.service;

import com.fruitmachine.backend.alert.entity.Alert;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskSummary;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/** Issue #93: what WorkOrderService needs from the task feature (implemented by WorkOrderTaskService; resolved lazily to avoid a cycle). */
public interface WorkOrderTaskHooks {
    /**
     * Default tasks for an alert handled by the work order (PRODUCT_EXPIRED → REMOVE with EXPIRED, DISPENSE_FAILED → CLEAR_JAM, on the
     * alert's slot). {@code actor} null: added by the system. {@code strict}: an assignee
     * who cannot operate the machine is a 400; otherwise the defaults are left out.
     */
    void alertDefaults(WorkOrder order, Alert alert, User actor, boolean strict);

    /** Issue #114: one REMOVE task (BATCH_BLOCKED, issue #118) per slot on a work order the system just created. */
    void recallBatch(WorkOrder order, Collection<UUID> slotIds, String instructions);

    Map<UUID, WorkOrderTaskSummary> summaries(Collection<UUID> workOrderIds);

    boolean hasTasks(UUID workOrderId);
}
