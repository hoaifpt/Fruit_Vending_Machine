package com.fruitmachine.backend.workorder.service;

import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/** Issue #185: tells open screens that a work order changed, in the transaction of the change: its readers and the user it is assigned to. */
@Component
@RequiredArgsConstructor
public class WorkOrderChanges {
    private final ApplicationEventPublisher events;

    public void changed(WorkOrder order) {
        changed(order, null);
    }

    /** @param previousAssignee who just lost the work order, so that it leaves their screen; null: nobody */
    public void changed(WorkOrder order, UUID previousAssignee) {
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.WORK_ORDER, order.getId(), order.getMachineId()));
        UUID assignee = order.getAssignee() == null ? null : order.getAssignee().getId();
        if (assignee != null) events.publishEvent(DataChangedEvent.to(assignee, RealtimeTopic.WORK_ORDER, order.getId(), order.getMachineId()));
        if (previousAssignee != null && !previousAssignee.equals(assignee))
            events.publishEvent(DataChangedEvent.to(previousAssignee, RealtimeTopic.WORK_ORDER, order.getId(), order.getMachineId()));
    }
}
