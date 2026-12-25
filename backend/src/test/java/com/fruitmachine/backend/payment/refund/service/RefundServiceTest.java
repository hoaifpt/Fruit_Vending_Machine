package com.fruitmachine.backend.payment.refund.service;

import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.dispense.repository.DispenseCommandRepository;
import com.fruitmachine.backend.machine.entity.Machine;
import com.fruitmachine.backend.order.entity.Order;
import com.fruitmachine.backend.order.enums.OrderStatus;
import com.fruitmachine.backend.order.repository.OrderRepository;
import com.fruitmachine.backend.payment.entity.Payment;
import com.fruitmachine.backend.payment.enums.PaymentStatus;
import com.fruitmachine.backend.payment.enums.RefundReason;
import com.fruitmachine.backend.payment.refund.dto.RefundPaymentRequest;
import com.fruitmachine.backend.payment.repository.PaymentRepository;
import com.fruitmachine.backend.support.UnitMocks;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.user.enums.UserStatus;
import com.fruitmachine.backend.user.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The refund decision table (reason, order status, paying payment), without Spring and without a database. */
class RefundServiceTest {
    static final Instant NOW = Instant.parse("2026-12-25T03:00:00Z");
    final UUID orderId = UUID.randomUUID(), admin = UUID.randomUUID();
    final PaymentRepository payments = mock(PaymentRepository.class);
    final OrderRepository orders = mock(OrderRepository.class);
    final DispenseCommandRepository dispenses = mock(DispenseCommandRepository.class);
    final UserRepository users = mock(UserRepository.class);
    final RefundService service = UnitMocks.build(RefundService.class, payments, orders, dispenses, users, Clock.fixed(NOW, ZoneOffset.UTC));
    final Order order = UnitMocks.withId(new Order(), orderId);
    final List<Payment> attempts = new ArrayList<>();

    @BeforeEach
    void anOrder() {
        UnitMocks.signIn(UnitMocks.principal(admin, UserStatus.ACTIVE, "ROLE_ADMIN"));
        order.setMachine(UnitMocks.withId(new Machine(), UUID.randomUUID()));
        order.setOrderCode("ORD-1");
        when(orders.findForUpdateById(orderId)).thenReturn(Optional.of(order));
        when(payments.findForUpdateByOrderId(orderId)).thenReturn(attempts);
        when(users.getReferenceById(admin)).thenReturn(UnitMocks.withId(new User(), admin));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    Payment payment(PaymentStatus status, int minutesAgo) {
        var payment = UnitMocks.withId(new Payment(), UUID.randomUUID());
        payment.setOrder(order);
        payment.setStatus(status);
        payment.setAmount(new BigDecimal("35000.00"));
        payment.setPaidAt(NOW.minusSeconds(60L * minutesAgo));
        attempts.add(payment);
        when(payments.findOrderIdById(payment.getId())).thenReturn(Optional.of(orderId));
        when(payments.findWithOrderById(payment.getId())).thenReturn(Optional.of(payment));
        return payment;
    }

    static RefundPaymentRequest request(RefundReason reason) {
        return new RefundPaymentRequest(reason, "FT-0001", reason == RefundReason.OTHER ? "Khách khiếu nại" : null, null);
    }

    void refused(Payment payment, RefundPaymentRequest request, String code) {
        PaymentStatus before = payment.getStatus();
        OrderStatus orderBefore = order.getStatus();
        assertThatThrownBy(() -> service.refund(payment.getId(), request)).isInstanceOf(ConflictException.class).hasMessageStartingWith(code);
        assertThat(payment.getStatus()).isEqualTo(before);
        assertThat(order.getStatus()).isEqualTo(orderBefore);
    }

    @ParameterizedTest
    @CsvSource({"DISPENSE_FAILED, DISPENSE_FAILED, REFUNDED", "COMPLETED, PRODUCT_QUALITY, REFUNDED", "COMPLETED, WRONG_ITEM, REFUNDED", "COMPLETED, SPOILED_FRUIT, REFUNDED",
            "COMPLETED, OTHER, REFUNDED", "DISPENSE_FAILED, OTHER, REFUNDED", "CANCELLED, LATE_PAYMENT, CANCELLED"})
    void aReasonThatFitsTheOrderIsRefunded(OrderStatus before, RefundReason reason, OrderStatus after) {
        order.setStatus(before);
        var payment = payment(PaymentStatus.SUCCESS, 5);
        service.refund(payment.getId(), request(reason));
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(payment.getRefundReason()).isEqualTo(reason);
        assertThat(payment.getRefundTransferRef()).isEqualTo("FT-0001");
        assertThat(payment.getRefundedAt()).isEqualTo(NOW);
        assertThat(payment.getRefundedBy().getId()).isEqualTo(admin);
        assertThat(order.getStatus()).isEqualTo(after);
    }

    @ParameterizedTest
    @CsvSource({"COMPLETED, DISPENSE_FAILED", "CANCELLED, DISPENSE_FAILED", "COMPLETED, LATE_PAYMENT", "DISPENSE_FAILED, PRODUCT_QUALITY", "CANCELLED, OTHER",
            "COMPLETED, DUPLICATE_PAYMENT"})
    void aReasonThatDoesNotFitIsRefused(OrderStatus status, RefundReason reason) {
        order.setStatus(status);
        refused(payment(PaymentStatus.SUCCESS, 5), request(reason), RefundService.REASON_MISMATCH);
    }

    @Test
    void onlyTheLaterPaymentIsADuplicateAndTheOrderStays() {
        order.setStatus(OrderStatus.COMPLETED);
        var first = payment(PaymentStatus.SUCCESS, 5);
        var second = payment(PaymentStatus.SUCCESS, 4);
        refused(first, request(RefundReason.DUPLICATE_PAYMENT), RefundService.REASON_MISMATCH);
        service.refund(second.getId(), request(RefundReason.DUPLICATE_PAYMENT));
        assertThat(second.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(first.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"PENDING_PAYMENT", "PAID", "DISPENSING"})
    void anUnfinishedOrderWaitsForItsResult(OrderStatus status) {
        order.setStatus(status);
        refused(payment(PaymentStatus.SUCCESS, 5), request(RefundReason.OTHER), RefundService.DISPENSE_IN_PROGRESS);
    }

    @Test
    void anUnfinishedDispenseCommandBlocksTheRefundToo() {
        order.setStatus(OrderStatus.DISPENSE_FAILED);
        when(dispenses.existsByOrderIdAndStatusIn(eq(orderId), any())).thenReturn(true);
        refused(payment(PaymentStatus.SUCCESS, 5), request(RefundReason.DISPENSE_FAILED), RefundService.DISPENSE_IN_PROGRESS);
    }

    @ParameterizedTest
    @CsvSource({"PENDING, PAYMENT_NOT_REFUNDABLE", "FAILED, PAYMENT_NOT_REFUNDABLE", "EXPIRED, PAYMENT_NOT_REFUNDABLE", "REFUNDED, PAYMENT_ALREADY_REFUNDED"})
    void onlyMoneyThatArrivedIsRefundedOnce(PaymentStatus status, String code) {
        order.setStatus(OrderStatus.DISPENSE_FAILED);
        refused(payment(status, 5), request(RefundReason.DISPENSE_FAILED), code);
    }

    @Test
    void aBankTransferIsRecordedOnce() {
        order.setStatus(OrderStatus.DISPENSE_FAILED);
        when(payments.existsByRefundTransferRef("FT-0001")).thenReturn(true);
        refused(payment(PaymentStatus.SUCCESS, 5), request(RefundReason.DISPENSE_FAILED), RefundService.TRANSFER_REF_USED);
    }

    @Test
    void theSameTransferRecordedAtTheSameMomentIsAConflictToo() {
        order.setStatus(OrderStatus.DISPENSE_FAILED);
        var payment = payment(PaymentStatus.SUCCESS, 5);
        doThrow(new DataIntegrityViolationException("unique")).when(payments).flush();
        assertThatThrownBy(() -> service.refund(payment.getId(), request(RefundReason.DISPENSE_FAILED))).isInstanceOf(ConflictException.class)
                .hasMessageStartingWith(RefundService.TRANSFER_REF_USED);
    }

    @Test
    void otherNeedsANote() {
        assertThatThrownBy(() -> service.refund(UUID.randomUUID(), new RefundPaymentRequest(RefundReason.OTHER, "FT-0001", "  ", null)))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void anUnknownPaymentIsNotFound() {
        assertThatThrownBy(() -> service.refund(UUID.randomUUID(), request(RefundReason.LATE_PAYMENT))).isInstanceOf(ResourceNotFoundException.class);
    }
}
