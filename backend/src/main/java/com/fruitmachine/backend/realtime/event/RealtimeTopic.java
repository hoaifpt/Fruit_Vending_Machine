package com.fruitmachine.backend.realtime.event;

import com.fruitmachine.backend.security.permission.Permissions;
import java.util.Set;

/** What changed, and the permissions (all of them) a user needs to be told. */
public enum RealtimeTopic {
    /** Staff holds ORDER_READ but may list only the failed orders of its machines, so it is not told about orders. id = order. */
    ORDER(Permissions.ORDER_READ, Permissions.WORK_ORDER_READ_ALL),
    /** id = payment. */
    PAYMENT(Permissions.PAYMENT_READ),
    /** The refund list; id = order. */
    REFUND(Permissions.REFUND_READ),
    /** id = alert. */
    ALERT(Permissions.ALERT_READ),
    /** Only ever sent to the users named by the event. */
    NOTIFICATION,
    /** id = work order. Staff hears of its own work orders only: events that name the assignee (and the previous one). */
    WORK_ORDER(Permissions.WORK_ORDER_READ_ALL),
    /** id = maintenance command. */
    MAINTENANCE_COMMAND(Permissions.MAINTENANCE_COMMAND_READ),
    /** id = machine; its columns' configuration and gates included. */
    MACHINE(Permissions.MACHINE_READ),
    /**
     * id = slot. Staff may read the stock of the machines of its open work orders only, so it is told that stock changed, but not where.
     * Never published without id but with a machineId: machineId is not part of the coalescing key.
     */
    INVENTORY(Set.of(Permissions.INVENTORY_READ, Permissions.WORK_ORDER_READ_ALL), Set.of(Permissions.INVENTORY_READ)),
    /** id = customer report. */
    CUSTOMER_REPORT(Permissions.CUSTOMER_REPORT_READ),
    /**
     * Kiosks only: what GET /kiosk/catalog shows may have changed. id = machine, null = every kiosk. Derived from INVENTORY and MACHINE by
     * RealtimeEventListener; published directly only for what is no change of a machine (product, discount setting).
     */
    CATALOG,
    /** id = user. */
    USER(Permissions.USER_READ),
    /** id = product. */
    PRODUCT(Permissions.PRODUCT_READ),
    /** id = product batch. */
    BATCH(Permissions.BATCH_READ),
    /** id = maintenance plan. Its current work order changes with WORK_ORDER. */
    MAINTENANCE_PLAN(Permissions.MAINTENANCE_PLAN_READ),
    /** Written with almost every change: only that there is something new. Always published without id. */
    AUDIT_LOG(Set.of(), Set.of(Permissions.AUDIT_LOG_READ)),
    /** The webhook endpoint is public: as AUDIT_LOG, so nobody can flood the screens. Always published without id. */
    WEBHOOK_LOG(Set.of(), Set.of(Permissions.PAYMENT_WEBHOOK_LOG_READ));

    /** What a user is told about a change of the topic. */
    public enum Detail {
        NOTHING,
        /** That something of the topic changed: a message without id and machineId, at most one per connection every few seconds. */
        TOPIC_ONLY,
        FULL
    }

    private final Set<String> required;
    private final Set<String> requiredForTopicOnly;

    RealtimeTopic(String... required) {
        this(Set.of(required), Set.of());
    }

    RealtimeTopic(Set<String> required, Set<String> requiredForTopicOnly) {
        this.required = required;
        this.requiredForTopicOnly = requiredForTopicOnly;
    }

    /** Kiosks are told about nothing else; which machine is checked per message. */
    public boolean forKiosks() {
        return this == ORDER || this == CATALOG;
    }

    /** By permission; NOTHING for a topic that is only sent to named users or to kiosks. */
    public Detail detailFor(Set<String> authorities) {
        if (!required.isEmpty() && authorities.containsAll(required)) return Detail.FULL;
        return !requiredForTopicOnly.isEmpty() && authorities.containsAll(requiredForTopicOnly) ? Detail.TOPIC_ONLY : Detail.NOTHING;
    }
}
