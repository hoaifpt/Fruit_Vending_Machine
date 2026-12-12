package com.fruitmachine.backend.customerreport.enums;

import java.util.Arrays;
import java.util.List;

/** What the customer reports (issues #74, #114), per form. */
public enum ReportType {
    /** Paid but no bowl came out. */
    PAID_NOT_RECEIVED(ReportForm.ORDER, "Đã thanh toán nhưng không nhận được hàng"),
    /** Another item than ordered came out: the column may have been loaded with the wrong product. */
    WRONG_ITEM(ReportForm.ORDER, "Nhận sai món"),
    /** The fruit was spoiled; replaced PRODUCT_QUALITY. */
    SPOILED_FRUIT(ReportForm.ORDER, "Trái cây hư"),
    /** Something is wrong with the machine. */
    MACHINE_FAULT(ReportForm.MACHINE, "Máy gặp sự cố"),
    SCREEN_FAULT(ReportForm.MACHINE, "Màn hình lỗi"),
    /** Anything else, reviewed by an administrator. */
    OTHER(ReportForm.MACHINE, "Khác");

    private final ReportForm form;
    private final String label;

    ReportType(ReportForm form, String label) {
        this.form = form;
        this.label = label;
    }

    public static List<ReportType> of(ReportForm form) {
        return Arrays.stream(values()).filter(type -> type.form == form).toList();
    }

    public ReportForm form() {
        return form;
    }

    public String label() {
        return label;
    }

    /** About the bowl itself: needs a photo, and is tied to the column and batch it came from. */
    public boolean aboutTheBowl() {
        return this == WRONG_ITEM || this == SPOILED_FRUIT;
    }
}
