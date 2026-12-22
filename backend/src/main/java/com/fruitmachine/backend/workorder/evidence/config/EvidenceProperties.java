package com.fruitmachine.backend.workorder.evidence.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.work-order.evidence.*}: limits of work order photos.
 *
 * @param maxAttachments photos added while working (not deleted) per work order; the check-out photo is always possible
 * @param uploadsPerMinute uploads per user per minute, check-in and check-out included
 * @param captureTimeTolerance EXIF capture time farther than this from the upload time is flagged
 */
@ConfigurationProperties("app.work-order.evidence")
public record EvidenceProperties(
        @DefaultValue("15") int maxAttachments,
        @DefaultValue("30") int uploadsPerMinute,
        @DefaultValue("PT30M") Duration captureTimeTolerance) {

    public EvidenceProperties {
        if (maxAttachments < 1 || maxAttachments > 100) throw new IllegalArgumentException("app.work-order.evidence.max-attachments must be 1..100");
        if (uploadsPerMinute < 1) throw new IllegalArgumentException("app.work-order.evidence.uploads-per-minute must be positive");
        if (captureTimeTolerance == null || captureTimeTolerance.isNegative()) throw new IllegalArgumentException("capture-time-tolerance must not be negative");
    }
}
