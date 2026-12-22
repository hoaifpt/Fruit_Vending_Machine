package com.fruitmachine.backend.payment.refund.service;

import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.dispense.event.DispenseFailedEvent;
import com.fruitmachine.backend.notification.enums.NotificationType;
import com.fruitmachine.backend.notification.enums.NotificationTargetType;
import com.fruitmachine.backend.notification.service.NotificationPublisher;
import com.fruitmachine.backend.notification.service.NotificationRequest;
import com.fruitmachine.backend.payment.refund.dto.RefundCandidateType;
import com.fruitmachine.backend.payment.refund.event.RefundCandidateCheckEvent;
import com.fruitmachine.backend.security.permission.Permissions;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Issue #106: every new refund candidate (DISPENSE_FAILED paid order, LATE_PAYMENT, DUPLICATE_PAYMENT, CUSTOMER_REPORT) is told to the
 * PAYMENT_REFUND holders once per payment (REFUND_CANDIDATE), after the change committed. A failure is logged and changes nothing else.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RefundCandidateNotifier {
    private final RefundQueryService queries;
    private final NotificationPublisher publisher;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void on(RefundCandidateCheckEvent event) {
        check(event.orderId());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void on(DispenseFailedEvent event) {
        check(event.orderId());
    }

    void check(UUID orderId) {
        try {
            if (!queries.mayHaveCandidates(orderId)) return;
            // Issue #162: a customer report of the order already rang the bell (its notification names the amount).
            if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM customer_reports WHERE order_id = ?)", Boolean.class, orderId))) return;
            for (var candidate : queries.candidatesOfOrder(orderId)) {
                publisher.write(NotificationRequest.of(NotificationType.REFUND_CANDIDATE,
                                "Cần hoàn " + money(candidate.amount()) + " cho " + candidate.orderCode(),
                                "Máy " + candidate.machineCode() + ", " + label(candidate.type()) + ": chuyển khoản trả khách rồi ghi nhận ở màn Hoàn tiền.")
                        .toHoldersOf(Permissions.PAYMENT_REFUND).severity(AlertSeverity.WARNING)
                        .target(NotificationTargetType.PAYMENT, candidate.paymentId()).dedupe("REFUND_CANDIDATE:" + candidate.paymentId()));
            }
        } catch (RuntimeException ex) {
            log.error("Refund candidates of order {} could not be announced", orderId, ex);
        }
    }

    static String label(RefundCandidateType type) {
        return switch (type) {
            case DISPENSE_FAILED -> "nhả hàng lỗi";
            case LATE_PAYMENT -> "thanh toán sau khi đơn đã hủy";
            case DUPLICATE_PAYMENT -> "thanh toán trùng";
            case CUSTOMER_REPORT -> "khách phản ánh";
        };
    }

    static String money(java.math.BigDecimal amount) {
        return com.fruitmachine.backend.notification.text.NotificationTexts.money(amount);
    }
}
