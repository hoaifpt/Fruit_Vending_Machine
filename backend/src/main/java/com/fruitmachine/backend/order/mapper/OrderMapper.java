package com.fruitmachine.backend.order.mapper;

import com.fruitmachine.backend.order.dto.*;
import com.fruitmachine.backend.order.entity.Order;
import com.fruitmachine.backend.order.entity.OrderItem;
import com.fruitmachine.backend.order.entity.OrderItemAllocation;
import com.fruitmachine.backend.payment.dto.KioskPaymentResponse;
import com.fruitmachine.backend.payment.dto.OrderRefundResponse;
import com.fruitmachine.backend.payment.dto.PaymentSummaryResponse;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class OrderMapper {
    private static final Comparator<OrderItem> LINE_ORDER =
            Comparator.comparing((OrderItem item) -> item.getProduct().getSku()).thenComparing(OrderItem::getId);

    public KioskOrderResponse kiosk(Order order, KioskPaymentResponse currentPayment) {
        List<KioskOrderItemResponse> lines = order.getItems().stream().sorted(LINE_ORDER)
                .map(item -> new KioskOrderItemResponse(item.getProduct().getId(), item.getProduct().getSku(), item.getProduct().getName(),
                        item.getQuantity(), item.getOriginalUnitPrice(), item.getUnitPrice(), item.getTotalPrice(), item.getDiscountPercent(),
                        item.getDiscountReason()))
                .toList();
        return new KioskOrderResponse(order.getId(), order.getOrderCode(), order.getMachine().getId(), order.getStatus(), lines,
                order.getSubtotal(), order.getDiscountAmount(), order.getTotalAmount(), order.getCreatedAt(), order.getExpiresAt(),
                order.getCancelledAt(), currentPayment);
    }

    public OrderSummaryResponse summary(Order order, long lines, long bowls) {
        return new OrderSummaryResponse(order.getId(), order.getOrderCode(), order.getMachine().getId(), order.getMachine().getCode(),
                order.getStatus(), lines, bowls, order.getDiscountAmount(), order.getTotalAmount(), order.getCreatedAt(), order.getExpiresAt(),
                order.getCancelledAt(), order.isDeliveredManually(), order.getDeliveredManuallyAt(), handedOverBy(order));
    }

    private static OrderActorResponse handedOverBy(Order order) {
        var by = order.getDeliveredManuallyBy();
        return by == null ? null : new OrderActorResponse(by.getId(), by.getFullName());
    }

    public OrderDetailResponse detail(Order order, Map<UUID, List<OrderItemAllocation>> allocations, List<PaymentSummaryResponse> payments,
            List<OrderRefundResponse> refunds) {
        List<OrderItemDetailResponse> lines = order.getItems().stream().sorted(LINE_ORDER)
                .map(item -> new OrderItemDetailResponse(item.getId(), item.getProduct().getId(), item.getProduct().getSku(),
                        item.getProduct().getName(), item.getQuantity(), item.getOriginalUnitPrice(), item.getUnitPrice(), item.getTotalPrice(),
                        item.getDiscountPercent(), item.getDiscountReason(),
                        allocations.getOrDefault(item.getId(), List.of()).stream().map(this::allocation).toList()))
                .toList();
        return new OrderDetailResponse(order.getId(), order.getOrderCode(), order.getMachine().getId(), order.getMachine().getCode(),
                order.getStatus(), order.getSubtotal(), order.getDiscountAmount(), order.getTotalAmount(), order.getCreatedAt(), order.getExpiresAt(),
                order.getPaidAt(), order.getCompletedAt(), order.getCancelledAt(), order.getRefundedAt(), lines, payments, refunds,
                order.isDeliveredManually(), order.getDeliveredManuallyAt(), handedOverBy(order));
    }

    private OrderAllocationResponse allocation(OrderItemAllocation allocation) {
        var item = allocation.getInventoryItem();
        return new OrderAllocationResponse(allocation.getId(), item.getId(), item.getSlot() == null ? null : item.getSlot().getSlotCode(),
                item.getBatch().getBatchCode(), item.getBatch().getExpiresAt(), allocation.getStatus(), allocation.getReleasedAt());
    }
}
