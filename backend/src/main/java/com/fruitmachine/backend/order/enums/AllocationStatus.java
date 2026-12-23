package com.fruitmachine.backend.order.enums;

import com.fruitmachine.backend.order.entity.Order;

/**
 * What became of the bowl an order was given. RESERVED and DISPENSED are live. RELEASED: the bowl went back on sale. REMOVED (issue #197): the
 * bowl was thrown away without reaching the customer. releasedAt is the moment of either.
 */
public enum AllocationStatus {
    RESERVED, DISPENSED, RELEASED, REMOVED
}
