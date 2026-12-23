package com.fruitmachine.backend.payment.enums;

/** Why a payment was refunded (issue #72); stored in payments.refund_reason. */
public enum RefundReason {
    /** The machine did not deliver the bowl of the paying payment; the order becomes REFUNDED. */
    DISPENSE_FAILED("Nhả hàng thất bại"),
    /** The money arrived after the order was cancelled; the order stays CANCELLED. */
    LATE_PAYMENT("Thanh toán muộn (đơn đã hủy)"),
    /** A second SUCCESS payment for the same order; the order is unchanged. */
    DUPLICATE_PAYMENT("Thanh toán trùng"),
    /** Delivered but the customer complained about the fruit; the order becomes REFUNDED. */
    PRODUCT_QUALITY("Chất lượng sản phẩm"),
    /** Issue #114: delivered, but another item than ordered; the order becomes REFUNDED. */
    WRONG_ITEM("Nhận sai món"),
    /** Issue #114: delivered, but the fruit was spoiled; the order becomes REFUNDED. */
    SPOILED_FRUIT("Trái cây hư"),
    /** Admin decision on a completed or failed order; a note is required. */
    OTHER("Lý do khác");

    private final String label;

    RefundReason(String label) {
        this.label = label;
    }

    /** Issue #197: Vietnamese, as the web shows it. */
    public String label() {
        return label;
    }
}
