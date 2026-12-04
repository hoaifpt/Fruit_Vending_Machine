package com.fruitmachine.backend.workorder.evidence.config;

import com.fruitmachine.backend.workorder.enums.WorkOrderType;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Issue #82, {@code app.work-order.evidence.*}: what a submission must carry. Missing types in before-min / after-min fall back to the
 * defaults (BEFORE: MAINTENANCE 1; AFTER: 1 for every type).
 *
 * @param atMachineMin AT_MACHINE photos the assignee uploads after the start of the current attempt
 * @param maxAttachments attachments (not deleted) per work order
 * @param uploadsPerMinute uploads per user per minute
 * @param captureTimeTolerance EXIF capture time farther than this from the upload time is flagged
 * @param reviewReminderAfter a review pending longer than this sends one reminder to the reviewers
 */
@ConfigurationProperties("app.work-order.evidence")
public record EvidenceProperties(
        @DefaultValue("1") int atMachineMin,
        Map<WorkOrderType, Integer> beforeMin,
        Map<WorkOrderType, Integer> afterMin,
        @DefaultValue("15") int maxAttachments,
        @DefaultValue("30") int uploadsPerMinute,
        @DefaultValue("PT30M") Duration captureTimeTolerance,
        @DefaultValue("PT24H") Duration reviewReminderAfter) {

    public EvidenceProperties {
        beforeMin = withDefaults(beforeMin, Map.of(WorkOrderType.RESTOCK, 0, WorkOrderType.MAINTENANCE, 1, WorkOrderType.INCIDENT, 0));
        afterMin = withDefaults(afterMin, Map.of(WorkOrderType.RESTOCK, 1, WorkOrderType.MAINTENANCE, 1, WorkOrderType.INCIDENT, 1));
        if (atMachineMin < 0 || atMachineMin > 10) throw new IllegalArgumentException("app.work-order.evidence.at-machine-min must be 0..10");
        if (maxAttachments < 1 || maxAttachments > 100) throw new IllegalArgumentException("app.work-order.evidence.max-attachments must be 1..100");
        if (uploadsPerMinute < 1) throw new IllegalArgumentException("app.work-order.evidence.uploads-per-minute must be positive");
        if (captureTimeTolerance == null || captureTimeTolerance.isNegative()) throw new IllegalArgumentException("capture-time-tolerance must not be negative");
        if (reviewReminderAfter == null || reviewReminderAfter.isNegative() || reviewReminderAfter.isZero())
            throw new IllegalArgumentException("app.work-order.evidence.review-reminder-after must be positive");
        int photos = atMachineMin;
        for (WorkOrderType type : WorkOrderType.values()) {
            if (beforeMin.get(type) < 0 || afterMin.get(type) < 0) throw new IllegalArgumentException("photo minimums must not be negative");
            if (photos + beforeMin.get(type) + afterMin.get(type) > maxAttachments)
                throw new IllegalArgumentException("the photo minimums of " + type + " exceed app.work-order.evidence.max-attachments");
        }
    }

    private static Map<WorkOrderType, Integer> withDefaults(Map<WorkOrderType, Integer> configured, Map<WorkOrderType, Integer> defaults) {
        var merged = new EnumMap<WorkOrderType, Integer>(defaults);
        if (configured != null) configured.forEach((type, value) -> merged.put(type, value == null ? defaults.get(type) : value));
        return Map.copyOf(merged);
    }

    public int beforeMin(WorkOrderType type) {
        return beforeMin.get(type);
    }

    public int afterMin(WorkOrderType type) {
        return afterMin.get(type);
    }
}
