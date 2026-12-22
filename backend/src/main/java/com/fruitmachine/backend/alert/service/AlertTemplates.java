package com.fruitmachine.backend.alert.service;

import com.fruitmachine.backend.alert.enums.AlertType;
import com.fruitmachine.backend.restock.dto.RestockSuggestionResponse;
import com.fruitmachine.backend.restock.dto.RestockSuggestionResponse.SlotSuggestion;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Vietnamese title/message of each alert, shown in the portal and copied to notifications. Responses also carry type and errorCode,
 * so a frontend may localize instead.
 */
public final class AlertTemplates {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM");

    private AlertTemplates() {
    }

    public static String title(AlertType type, String errorCode) {
        return switch (type) {
            case MACHINE_OFFLINE -> "Máy mất kết nối";
            case HIGH_TEMPERATURE -> "Nhiệt độ quá cao";
            case LOW_TEMPERATURE -> "Nhiệt độ quá thấp";
            case LOW_STOCK -> "Ngăn sắp hết hàng";
            case PRODUCT_EXPIRING -> "Hàng sắp hết hạn";
            case PRODUCT_EXPIRED -> "Hàng đã hết hạn";
            case DISPENSE_FAILED -> "Nhả hàng thất bại";
            // Issue #162: the fault itself, in Vietnamese (never the code).
            case HARDWARE_FAULT -> com.fruitmachine.backend.notification.text.NotificationTexts.fault(errorCode);
        };
    }

    public static String offline(String machineCode) {
        return "Máy " + machineCode + " không gửi tín hiệu quá ngưỡng cho phép hoặc đã báo mất kết nối.";
    }

    /**
     * Issue #146, e.g. "Máy FV-01: nhiệt độ 9,5 °C ngoài khoảng 2–8 °C lúc 13:05 15/12/2026. Máy vẫn bán: kiểm tra làm lạnh." Vietnamese numbers (comma
     * decimal, no trailing zeros); {@code at} is when the alert is raised, in the business zone.
     */
    public static String temperature(String machineCode, BigDecimal value, BigDecimal min, BigDecimal max, java.time.Instant at, ZoneId zone) {
        return "Máy " + machineCode + ": nhiệt độ " + number(value) + " °C ngoài khoảng " + number(min) + "–" + number(max) + " °C lúc "
                + DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy").withZone(zone).format(at) + ". Máy vẫn bán: kiểm tra làm lạnh.";
    }

    /** A number the Vietnamese way: comma decimal, trailing zeros removed (9.50 → 9,5; 8.0 → 8). */
    static String number(BigDecimal value) {
        if (value == null) return "?";
        String plain = value.stripTrailingZeros().toPlainString();
        return plain.replace('.', ',');
    }

    /** Issue #110, e.g. "Ngăn A máy FV-01 còn 2/10 hộp Xoài cắt, đề xuất nạp 8 hộp (lô L-1205, HSD 13/12)". */
    public static String lowStock(String machineCode, long sellable, SlotSuggestion slot, ZoneId zone) {
        var product = slot.suggestedProduct();
        var text = new StringBuilder("Ngăn ").append(slot.slotCode()).append(" máy ").append(machineCode).append(" còn ").append(sellable).append('/')
                .append(slot.refillTarget()).append(" hộp").append(product == null ? "" : " " + product.name());
        if (slot.suggestedLoadQuantity() <= 0) return text.toString();
        text.append(slot.suggestedAction() == RestockSuggestionResponse.Action.EMPTY_THEN_LOAD ? ", đề xuất xả ngăn rồi nạp " : ", đề xuất nạp ")
                .append(slot.suggestedLoadQuantity()).append(" hộp");
        if (product == null) return text.toString();
        var batch = slot.suggestedBatch();
        if (batch == null) return text.append(" (không có lô còn hạn để nạp)").toString();
        return text.append(" (lô ").append(batch.code()).append(", HSD ").append(DAY.format(batch.expiresAt().atZone(zone)))
                .append(slot.batchShort() ? ", chỉ còn " + batch.remaining() + " hộp)" : ")").toString();
    }

    public static String expiring(String machineCode, String slotCode, long bowls) {
        return "Máy " + machineCode + ", ngăn " + slotCode + ": " + bowls + " hộp sắp hết hạn.";
    }

    public static String expired(String machineCode, String slotCode, long bowls) {
        return "Máy " + machineCode + ", ngăn " + slotCode + ": " + bowls + " hộp đã hết hạn, cần gỡ khỏi máy.";
    }

    public static String dispenseFailed(String machineCode, String slotCode, String commandCode, String reason, boolean bowlReturned) {
        return "Máy " + machineCode + ", ngăn " + slotCode + ": lệnh " + commandCode + " thất bại (" + com.fruitmachine.backend.notification.text.NotificationTexts.dispenseReason(reason) + "). "
                + (bowlReturned ? "Hộp chưa rời máy và đã được trả lại." : "Không rõ hộp đã rơi chưa: kiểm tra ngăn, máy đã chuyển sang bảo trì.");
    }

    public static String hardwareFault(String machineCode, String errorCode, boolean maintenance) {
        return "Máy " + machineCode + " báo: " + com.fruitmachine.backend.notification.text.NotificationTexts.fault(errorCode).toLowerCase(java.util.Locale.ROOT) + "." + (maintenance ? " Máy đã chuyển sang bảo trì." : "");
    }
}
