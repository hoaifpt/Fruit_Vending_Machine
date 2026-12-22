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
    NOTIFICATION;

    private final Set<String> required;

    RealtimeTopic(String... required) {
        this.required = Set.of(required);
    }

    /** By permission; false for a topic that is only sent to named users. */
    public boolean readableWith(Set<String> authorities) {
        return !required.isEmpty() && authorities.containsAll(required);
    }
}
