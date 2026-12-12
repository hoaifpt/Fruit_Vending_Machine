package com.fruitmachine.backend.workorder.service;

import com.fruitmachine.backend.workorder.dto.CheckOutRequest;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.enums.WorkOrderType;

/**
 * Extension point (issue #66, used by restock #68): type-specific checks before a work order may be completed. Throw a
 * ConflictException (or BadRequestException) to refuse. Called under the work order row lock, inside the completing transaction.
 */
public interface WorkOrderCompletionCheck {
    boolean supports(WorkOrderType type);

    void check(WorkOrder workOrder, CheckOutRequest request);

    /** Adds a summary to the CHECKED_OUT history event. */
    default void summarize(WorkOrder workOrder, ObjectNode details) {
    }
}
