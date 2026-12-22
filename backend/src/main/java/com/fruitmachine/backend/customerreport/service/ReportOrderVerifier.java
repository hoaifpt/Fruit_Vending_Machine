package com.fruitmachine.backend.customerreport.service;

import com.fruitmachine.backend.customerreport.enums.ReportType;
import com.fruitmachine.backend.customerreport.enums.ReportVerdict;
import com.fruitmachine.backend.dispense.enums.DispenseStatus;
import com.fruitmachine.backend.dispense.repository.DispenseCommandRepository;
import com.fruitmachine.backend.order.enums.OrderStatus;
import com.fruitmachine.backend.payment.enums.PaymentStatus;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * What the backend knows about the order of a report (issue #74 §4.1). Since issue #114 the order always comes from its own link, so it is
 * certain. The result is stored for administrators only; the public response never reveals it.
 */
@Component
@RequiredArgsConstructor
public class ReportOrderVerifier {
    private static final EnumSet<DispenseStatus> UNFINISHED_DISPENSE = EnumSet.of(DispenseStatus.PENDING, DispenseStatus.SENT, DispenseStatus.ACKNOWLEDGED);

    /** @param bowl where the sold bowl came from; null unless the report is about the bowl and one was dispensed */
    public record Result(ReportVerdict verdict, UUID orderId, SoldBowl bowl) {
    }

    public record SoldBowl(UUID batchId, String batchCode, UUID slotId, String slotCode) {
    }

    private final EntityManager entityManager;
    private final DispenseCommandRepository dispenseCommands;

    public Result known(ReportType type, UUID orderId, OrderStatus status) {
        ReportVerdict verdict = verdict(orderId, status);
        return new Result(verdict, orderId, type.aboutTheBowl() ? soldBowl(orderId) : null);
    }

    private ReportVerdict verdict(UUID orderId, OrderStatus status) {
        List<Object[]> paid = entityManager.createQuery("select p.id, p.status, p.paidAt from Payment p where p.order.id = :order"
                + " and p.status in (:paid)", Object[].class)
                .setParameter("order", orderId).setParameter("paid", List.of(PaymentStatus.SUCCESS, PaymentStatus.REFUNDED)).getResultList();
        // The paying payment is the first money that arrived (as in the refund rules of issue #72).
        PaymentStatus paying = paid.stream()
                .min(Comparator.comparing((Object[] row) -> (Instant) row[2], Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(row -> (UUID) row[0]))
                .map(row -> (PaymentStatus) row[1]).orElse(null);
        if (status == OrderStatus.REFUNDED || paying == PaymentStatus.REFUNDED) return ReportVerdict.ALREADY_REFUNDED;
        if (status == OrderStatus.PAID || status == OrderStatus.DISPENSING || dispenseCommands.existsByOrderIdAndStatusIn(orderId, UNFINISHED_DISPENSE))
            return ReportVerdict.DISPENSE_PENDING;
        return switch (status) {
            case DISPENSE_FAILED -> paying == PaymentStatus.SUCCESS ? ReportVerdict.REFUND_ELIGIBLE : ReportVerdict.NOT_PAID;
            case COMPLETED -> ReportVerdict.DELIVERED_PER_MACHINE;
            case CANCELLED -> paying == PaymentStatus.SUCCESS ? ReportVerdict.REFUND_ELIGIBLE : ReportVerdict.NOT_PAID;
            default -> ReportVerdict.NOT_PAID;
        };
    }

    /** The bowl sold for the order (its allocation, also when the machine could not confirm the delivery); none when it was given back. */
    private SoldBowl soldBowl(UUID orderId) {
        List<?> rows = entityManager.createNativeQuery("SELECT i.batch_id, b.batch_code, i.slot_id, s.slot_code FROM order_item_allocations a"
                + " JOIN order_items oi ON oi.id = a.order_item_id JOIN inventory_items i ON i.id = a.inventory_item_id JOIN product_batches b ON b.id = i.batch_id"
                + " JOIN machine_slots s ON s.id = i.slot_id WHERE oi.order_id = ? AND a.status <> 'RELEASED' ORDER BY (a.status = 'DISPENSED') DESC, a.id LIMIT 1")
                .setParameter(1, orderId).getResultList();
        if (rows.isEmpty()) return null;
        Object[] row = (Object[]) rows.getFirst();
        return new SoldBowl((UUID) row[0], (String) row[1], (UUID) row[2], (String) row[3]);
    }
}
