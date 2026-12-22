package com.fruitmachine.backend.order.event;

import java.util.UUID;

/** Issue #116: published inside the transaction that delivered the order by hand; its open customer reports are closed in the same transaction. */
public record OrderHandedOverEvent(UUID orderId, UUID actorId) {
}
