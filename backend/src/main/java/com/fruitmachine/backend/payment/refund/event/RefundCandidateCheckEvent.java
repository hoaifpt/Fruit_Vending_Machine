package com.fruitmachine.backend.payment.refund.event;

import java.util.UUID;

/**
 * Issue #106: something that can make a payment of the order a refund candidate happened (a late or duplicate payment was recorded, a
 * customer report about the order arrived, the order completed); RefundCandidateNotifier checks the order after the commit and tells the PAYMENT_REFUND
 * holders once per payment.
 */
public record RefundCandidateCheckEvent(UUID orderId) { }
