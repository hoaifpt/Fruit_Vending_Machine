package com.fruitmachine.backend.order.entity;

import com.fruitmachine.backend.common.entity.CreatedEntity;
import com.fruitmachine.backend.machine.entity.Machine;
import com.fruitmachine.backend.order.enums.OrderStatus;
import com.fruitmachine.backend.payment.entity.Payment;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "orders", uniqueConstraints = @UniqueConstraint(columnNames = {"id", "machine_id"}))
@Getter
@Setter
@NoArgsConstructor
public class Order extends CreatedEntity {
    @Column(name = "order_code", length = 64, nullable = false, unique = true)
    private String orderCode;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "machine_id", nullable = false)
    private Machine machine;

    @Column(name = "machine_id", nullable = false, insertable = false, updatable = false)
    @Setter(AccessLevel.NONE)
    private UUID machineId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", length = 24, nullable = false)
    private OrderStatus status = OrderStatus.PENDING_PAYMENT;

    @Column(name = "subtotal", precision = 12, scale = 2, nullable = false)
    private BigDecimal subtotal;

    /** subtotal - totalAmount (issue #61, CHECK in V18); 0 for orders without a discount. */
    @Column(name = "discount_amount", precision = 12, scale = 2, nullable = false)
    private BigDecimal discountAmount = BigDecimal.ZERO;

    /** Amount charged: the payment amount. */
    @Column(name = "total_amount", precision = 12, scale = 2, nullable = false)
    private BigDecimal totalAmount;

    /** Issue #113: token of the order's public report link (valid 7 days); a secret of the customer: never in responses, logs or audit rows. */
    @Column(name = "report_token", length = 32, unique = true, updatable = false)
    private String reportToken;

    @Column(name = "paid_at", columnDefinition = "timestamptz")
    private Instant paidAt;

    @Column(name = "completed_at", columnDefinition = "timestamptz")
    private Instant completedAt;

    @Column(name = "cancelled_at", columnDefinition = "timestamptz")
    private Instant cancelledAt;

    @Column(name = "expires_at", columnDefinition = "timestamptz")
    private Instant expiresAt;

    /** Issue #116: Staff handed the jammed bowl to the customer; set together with _at and _by (CHECK ck_orders_manual_delivery). */
    @Column(name = "delivered_manually", nullable = false)
    private boolean deliveredManually;

    @Column(name = "delivered_manually_at", columnDefinition = "timestamptz")
    private Instant deliveredManuallyAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "delivered_manually_by")
    private com.fruitmachine.backend.user.entity.User deliveredManuallyBy;

    /** Set only together with status REFUNDED (issue #72, CHECK ck_orders_refunded). */
    @Column(name = "refunded_at", columnDefinition = "timestamptz")
    private Instant refundedAt;

    @OneToMany(mappedBy = "order", fetch = FetchType.LAZY)
    @Setter(AccessLevel.NONE)
    private Set<OrderItem> items = new HashSet<>();

    @OneToMany(mappedBy = "order", fetch = FetchType.LAZY)
    @Setter(AccessLevel.NONE)
    private Set<Payment> payments = new HashSet<>();
}
