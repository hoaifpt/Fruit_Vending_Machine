package com.fruitmachine.backend.notification.text;

import com.fruitmachine.backend.customerreport.enums.ReportVerdict;
import com.fruitmachine.backend.workorder.enums.WorkOrderType;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;

/**
 * Issue #162: the words of notifications, alerts and generated work order descriptions in one place. Vietnamese only, no enum names or codes,
 * "hộp" (never "tô"), money as {@code 2.000 ₫}, times as {@code HH:mm dd/MM/yyyy} in the business zone.
 */
public final class NotificationTexts {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");

    /** Faults and reboots the machine reports (HARDWARE_FAULT error codes). */
    private static final Map<String, String> FAULTS = Map.ofEntries(
            Map.entry("SERVO_INIT_FAILED", "Lỗi khởi động động cơ cửa"),
            Map.entry("GATE_POSITION_UNKNOWN", "Không rõ vị trí cửa ngăn"),
            Map.entry("CONTROLLER_FAULT", "Lỗi bộ điều khiển"),
            Map.entry("IR_SENSOR_STUCK", "Cảm biến đếm hộp bị kẹt"),
            Map.entry("IR_SENSOR_DISCONNECTED", "Mất kết nối cảm biến đếm hộp"),
            Map.entry("UNEXPECTED_BOWL_DETECTED", "Phát hiện hộp rơi ngoài lệnh"),
            Map.entry("TEMP_SENSOR_ERROR", "Lỗi cảm biến nhiệt độ"),
            Map.entry("MULTIPLE_BOWLS_DETECTED", "Rơi nhiều hộp"),
            Map.entry("REBOOT_WATCHDOG", "Máy tự khởi động lại do treo"),
            Map.entry("REBOOT_PANIC", "Máy khởi động lại do lỗi phần mềm"),
            Map.entry("REBOOT_BROWNOUT", "Máy khởi động lại do sụt điện"),
            Map.entry("UNKNOWN_FAULT", "Lỗi không xác định"));

    /** Why a dispense failed (dispense failure reasons). */
    private static final Map<String, String> DISPENSE_REASONS = Map.ofEntries(
            Map.entry("NO_BOWL_DETECTED", "không thấy hộp rơi xuống"),
            Map.entry("CONTROLLER_FAULT", "lỗi bộ điều khiển"),
            Map.entry("MANUAL_STOP", "máy bị dừng tay"),
            Map.entry("INTERRUPTED_BY_REBOOT", "máy khởi động lại giữa chừng"),
            Map.entry("INVALID_COLUMN", "ngăn không hợp lệ"),
            Map.entry("INVALID_COMMAND_ID", "mã lệnh không hợp lệ"),
            Map.entry("UNSUPPORTED_SCHEMA", "máy không hỗ trợ phiên bản lệnh"),
            Map.entry("COLUMN_OPEN", "cửa ngăn đang mở"),
            Map.entry("BUSY", "máy đang bận"),
            Map.entry("ABORTED_UNSPECIFIED", "máy dừng lệnh"),
            Map.entry("RESULT_TIMEOUT", "máy không trả kết quả"),
            Map.entry("NOT_DELIVERED", "lệnh không tới được máy"),
            Map.entry("LEGACY_UNKNOWN", "không rõ nguyên nhân"));

    private NotificationTexts() {
    }

    public static String workOrderType(WorkOrderType type) {
        if (type == null) return "Công việc";
        return switch (type) {
            case RESTOCK -> "Nạp hàng";
            case MAINTENANCE -> "Bảo trì";
            case INCIDENT -> "Sự cố";
        };
    }

    /** "phiếu nạp hàng", "phiếu bảo trì", "phiếu sự cố". */
    public static String workOrder(WorkOrderType type) {
        return "phiếu " + workOrderType(type).toLowerCase(Locale.ROOT);
    }

    public static String fault(String code) {
        if (code == null) return FAULTS.get("UNKNOWN_FAULT");
        return FAULTS.getOrDefault(code, FAULTS.get("UNKNOWN_FAULT"));
    }

    public static String dispenseReason(String reason) {
        if (reason == null) return DISPENSE_REASONS.get("LEGACY_UNKNOWN");
        return DISPENSE_REASONS.getOrDefault(reason, DISPENSE_REASONS.get("LEGACY_UNKNOWN"));
    }

    public static String verdict(ReportVerdict verdict) {
        if (verdict == null) return "Chưa xác định";
        return switch (verdict) {
            case NOT_APPLICABLE -> "Không gắn với đơn";
            case ORDER_NOT_FOUND -> "Không tìm thấy đơn";
            case REFUND_ELIGIBLE -> "Đơn đủ điều kiện hoàn tiền";
            case DISPENSE_PENDING -> "Máy đang nhả hàng";
            case DELIVERED_PER_MACHINE -> "Máy ghi đã nhả hàng";
            case ALREADY_REFUNDED -> "Đơn đã được hoàn tiền";
            case NOT_PAID -> "Đơn chưa thanh toán";
        };
    }

    /** 2000 → "2.000 ₫". */
    public static String money(BigDecimal amount) {
        if (amount == null) return "? ₫";
        return digits(amount) + " ₫";
    }

    /** 35.000 */
    public static String digits(BigDecimal amount) {
        return NumberFormat.getIntegerInstance(Locale.of("vi", "VN")).format(amount.setScale(0, RoundingMode.HALF_UP));
    }

    public static String time(Instant at, ZoneId zone) {
        return at == null ? "không có" : TIME.withZone(zone).format(at);
    }

    /** Issue #162: which work order handles it, e.g. "Phiếu sự cố WO-…, chưa giao." or "Phiếu sự cố WO-…, đang giao cho An." */
    public static String workOrderSentence(WorkOrderType type, String code, String assigneeName) {
        if (code == null) return "";
        return " Phiếu " + workOrderType(type).toLowerCase(Locale.ROOT) + " " + code
                + (assigneeName == null ? ", chưa giao." : ", đang giao cho " + assigneeName + ".");
    }

    /** " · máy FV-01, ngăn A" (slot optional). */
    public static String where(String machineCode, String slotCode) {
        return " · máy " + machineCode + (slotCode == null ? "" : ", ngăn " + slotCode);
    }
}
