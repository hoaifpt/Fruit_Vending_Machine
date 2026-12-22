package com.fruitmachine.backend.config.properties;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Maintenance command delivery (issue #64). Unfinished commands are re-sent every {@code resendInterval} with the same code;
 * no ACCEPTED within {@code acceptTimeout} of creation fails the command; no COMPLETED within {@code completeTimeout} of ACCEPTED
 * leaves it to Staff (NEEDS_RECONCILIATION). The dispatcher ticks every {@code dispatcher.interval}. Issues #91, #118: gates open longer than
 * {@code columnOpenReminderAfter} are reminded once by the health check. Issue #174: FEED_ONE closes the upper gate {@code feedHold} after the
 * machine reported it open (the bowl falls into position meanwhile).
 */
@ConfigurationProperties("app.maintenance-command")
public record MaintenanceCommandProperties(
        @DefaultValue("PT5S") Duration resendInterval,
        @DefaultValue("PT30S") Duration acceptTimeout,
        @DefaultValue("PT90S") Duration completeTimeout,
        @DefaultValue Dispatcher dispatcher,
        @DefaultValue("PT15M") Duration columnOpenReminderAfter,
        @DefaultValue("PT0.7S") Duration feedHold) {
    public MaintenanceCommandProperties {
        positive(feedHold, "app.maintenance-command.feed-hold");
        positive(resendInterval, "app.maintenance-command.resend-interval");
        positive(acceptTimeout, "app.maintenance-command.accept-timeout");
        positive(completeTimeout, "app.maintenance-command.complete-timeout");
        positive(columnOpenReminderAfter, "app.maintenance-command.column-open-reminder-after");
    }

    public record Dispatcher(@DefaultValue("true") boolean enabled, @DefaultValue("PT1S") Duration interval) {
        public Dispatcher {
            positive(interval, "app.maintenance-command.dispatcher.interval");
        }
    }

    private static void positive(Duration value, String name) {
        if (value == null || value.isZero() || value.isNegative()) throw new IllegalArgumentException(name + " must be positive");
    }
}
