package com.fruitmachine.backend.order.service;

import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.config.properties.OrderProperties;
import com.fruitmachine.backend.machine.repository.MachineRepository;
import com.fruitmachine.backend.order.dto.*;
import com.fruitmachine.backend.order.entity.Order;
import com.fruitmachine.backend.order.entity.OrderItem;
import com.fruitmachine.backend.order.entity.OrderItemAllocation;
import com.fruitmachine.backend.order.enums.OrderStatus;
import com.fruitmachine.backend.order.mapper.OrderMapper;
import com.fruitmachine.backend.order.repository.OrderItemAllocationRepository;
import com.fruitmachine.backend.order.repository.OrderItemRepository;
import com.fruitmachine.backend.order.repository.OrderRepository;
import com.fruitmachine.backend.payment.dto.KioskPaymentResponse;
import com.fruitmachine.backend.payment.dto.OrderRefundResponse;
import com.fruitmachine.backend.payment.enums.PaymentStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import com.fruitmachine.backend.payment.mapper.PaymentMapper;
import com.fruitmachine.backend.payment.repository.PaymentRepository;
import com.fruitmachine.backend.pricing.model.BowlPrice;
import com.fruitmachine.backend.pricing.service.PricingService;
import com.fruitmachine.backend.pricing.service.PricingSettingsService;
import com.fruitmachine.backend.product.entity.Product;
import com.fruitmachine.backend.product.enums.ProductStatus;
import com.fruitmachine.backend.product.repository.ProductRepository;
import com.fruitmachine.backend.security.kiosk.AuthenticatedKiosk;
import jakarta.persistence.criteria.Predicate;
import jakarta.validation.Valid;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import com.fruitmachine.backend.security.permission.Permissions;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

@Service
@RequiredArgsConstructor
@Validated
@EnableConfigurationProperties(OrderProperties.class)
public class OrderService {
    private static final int MAX_CODE_ATTEMPTS = 3;
    public static final String KIOSK_ORDER_IN_PROGRESS = "KIOSK_ORDER_IN_PROGRESS";
    /** Issue #136: Staff may list only the DISPENSE_FAILED orders of a machine in their scope. */
    public static final String ORDER_SCOPE_RESTRICTED = "ORDER_SCOPE_RESTRICTED";
    private static final Set<String> SORT_FIELDS = Set.of("createdAt", "totalAmount", "orderCode");

    private final OrderRepository orders;
    private final OrderItemRepository orderItems;
    private final OrderItemAllocationRepository allocations;
    private final ProductRepository products;
    private final MachineRepository machines;
    private final OrderReservationService reservations;
    private final OrderCodeGenerator codes;
    private final OrderMapper mapper;
    private final PaymentRepository paymentRepository;
    private final PaymentMapper paymentMapper;
    private final OrderProperties properties;
    private final PricingService pricing;
    private final PricingSettingsService pricingSettings;
    private final Clock clock;
    /** Issue #136 (X4): Staff reads only the jammed orders of the machines of their open work orders. */
    private final com.fruitmachine.backend.workorder.service.MachineScope scope;
    private final com.fruitmachine.backend.machine.service.MachineSaleGate saleGate;
    private final org.springframework.context.ApplicationEventPublisher events;

    /**
     * Reserves exactly one bowl atomically: the head (next bowl to dispense) of a sellable slot. Lock order: Product
     * (share), Machine (share), candidate Slots (update, id order), head InventoryItem (update). Loading takes
     * Product, Batch, Machine, Slot and removal Slot, InventoryItem, so no cycle exists.
     */
    @Transactional
    @PreAuthorize("hasRole('KIOSK')")
    public KioskOrderResponse createOrder(AuthenticatedKiosk kiosk, @Valid CreateOrderRequest request) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Instant expiresAt = now.plus(properties.reservationTtl()).truncatedTo(ChronoUnit.MICROS);

        // The product is loaded through the shared lock so a concurrent deactivation cannot be missed.
        Product product = products.findForShareById(request.productId()).orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        if (product.getStatus() != ProductStatus.ACTIVE) throw new ConflictException("Product is not available for ordering");
        // Issue #78: the machine row is locked exclusively so concurrent creates on one machine serialize (one open order limit).
        var machine = machines.findForUpdateById(kiosk.machineId()).orElseThrow(() -> new ResourceNotFoundException("Machine not found"));
        // Issue #151: an offline machine could not dispense; refused before the open-order limit and before any reservation.
        var blocked = saleGate.check(machine, clock.instant());
        if (blocked.isPresent()) {
            if (blocked.get() == com.fruitmachine.backend.machine.enums.SaleBlockReason.OFFLINE)
                throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.MACHINE_OFFLINE, Map.of("machineCode", machine.getCode()),
                        "Machine is offline and is not accepting orders");
            throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.MACHINE_NOT_ACCEPTING_ORDERS, Map.of("reason", blocked.get().name()),
                    "Machine is not accepting orders");
        }
        List<Order> open = orders.findOpenPendingByMachineId(machine.getId(), now);
        if (open.size() >= properties.maxOpenOrdersPerMachine()) {
            Order existing = open.getFirst();
            throw new ConflictException(KIOSK_ORDER_IN_PROGRESS + ": the machine already has an order waiting for payment; resume or cancel it",
                    Map.of("orderId", existing.getId().toString(), "status", existing.getStatus().name()));
        }
        var bowl = reservations.selectHead(machine.getId(), product.getId(), expiresAt);
        // Issue #61: priced from the bowl actually reserved (under its row lock) with the setting read in this transaction; locked
        // here and never recalculated (payment, retry, expiry, webhook). The catalog price may differ; the kiosk shows totalAmount.
        BowlPrice price = pricing.priceFor(product, bowl.getBatch(), now, pricingSettings.current());

        var order = new Order();
        order.setMachine(machine);
        order.setStatus(OrderStatus.PENDING_PAYMENT);
        order.setOrderCode(newOrderCode());
        order.setReportToken(com.fruitmachine.backend.customerreport.service.ReportSupport.newReportToken());
        order.setExpiresAt(expiresAt);
        // One purchase = one bowl; immutable price snapshot, later product price or discount changes never alter an existing order.
        order.setSubtotal(price.originalPrice());
        order.setDiscountAmount(price.discountAmount());
        order.setTotalAmount(price.unitPrice());
        orders.saveAndFlush(order);
        var item = new OrderItem();
        item.setOrder(order);
        item.setProduct(product);
        item.setQuantity(1);
        item.setOriginalUnitPrice(price.originalPrice());
        item.setUnitPrice(price.unitPrice());
        item.setTotalPrice(price.unitPrice());
        item.setDiscountPercent((short) price.discountPercent());
        item.setDiscountReason(price.reason());
        orderItems.saveAndFlush(item);
        order.getItems().add(item);
        reservations.reserve(order, item, bowl, now);
        orders.flush();
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.ORDER, order.getId(), machine.getId()));
        return mapper.kiosk(order, null);
    }

    /** Issue #78: the machine's open order (PENDING_PAYMENT, PAID or DISPENSING) with its current payment, so a reloaded kiosk resumes it. */
    @Transactional(readOnly = true)
    @PreAuthorize("hasRole('KIOSK')")
    public Optional<KioskOrderResponse> currentKioskOrder(AuthenticatedKiosk kiosk) {
        return orders.findFirstByMachineIdAndStatusInOrderByCreatedAtDescIdDesc(kiosk.machineId(),
                        List.of(OrderStatus.PENDING_PAYMENT, OrderStatus.PAID, OrderStatus.DISPENSING))
                .map(order -> mapper.kiosk(order, currentPayment(order)));
    }

    @Transactional(readOnly = true)
    @PreAuthorize("hasRole('KIOSK')")
    public KioskOrderResponse getKioskOrder(AuthenticatedKiosk kiosk, UUID orderId) {
        // Other machine and missing are indistinguishable by design.
        var order = orders.findWithItemsByIdAndMachineId(orderId, kiosk.machineId()).orElseThrow(OrderService::missing);
        return mapper.kiosk(order, currentPayment(order));
    }

    @Transactional
    @PreAuthorize("hasRole('KIOSK')")
    public KioskOrderResponse cancelKioskOrder(AuthenticatedKiosk kiosk, UUID orderId) {
        // Lock order: Order, then InventoryItems (inside release).
        Order order = orders.findForUpdateByIdAndMachineId(orderId, kiosk.machineId()).orElseThrow(OrderService::missing);
        if (order.getStatus() == OrderStatus.PENDING_PAYMENT) {
            reservations.release(order, OrderReservationService.REASON_CANCELLED, clock.instant().truncatedTo(ChronoUnit.MICROS));
        } else if (order.getStatus() != OrderStatus.CANCELLED) {
            throw new ConflictException("Only PENDING_PAYMENT orders can be cancelled");
        }
        return mapper.kiosk(order, currentPayment(order));
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_ORDER_READ)
    public OrderPageResponse list(int page, int size, OrderStatus status, UUID machineId, Instant createdFrom, Instant createdTo,
            String search, String sort, Boolean discounted) {
        if (scope.current().isPresent() && (machineId == null || status != OrderStatus.DISPENSE_FAILED || !scope.allows(machineId)))
            throw new com.fruitmachine.backend.common.exception.ForbiddenException(ORDER_SCOPE_RESTRICTED + ": Staff lists only the DISPENSE_FAILED orders "
                    + "of a machine of their open work orders (machineId and status=DISPENSE_FAILED)");
        Specification<Order> filter = (root, query, cb) -> {
            var predicates = new ArrayList<Predicate>();
            if (status != null) predicates.add(cb.equal(root.get("status"), status));
            if (machineId != null) predicates.add(cb.equal(root.get("machine").get("id"), machineId));
            if (createdFrom != null) predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), createdFrom));
            if (createdTo != null) predicates.add(cb.lessThan(root.get("createdAt"), createdTo));
            if (discounted != null) predicates.add(discounted ? cb.greaterThan(root.get("discountAmount"), java.math.BigDecimal.ZERO)
                    : cb.equal(root.get("discountAmount"), java.math.BigDecimal.ZERO));
            if (search != null && !search.isBlank()) {
                String literal = search.strip().toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
                predicates.add(cb.like(cb.lower(root.get("orderCode")), "%" + literal + "%", '\\'));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        var result = orders.findAll(filter, pageRequest(page, size, sort));
        Map<UUID, OrderItemRepository.LineCount> counts = result.isEmpty() ? Map.of()
                : orderItems.countLines(result.getContent().stream().map(Order::getId).toList()).stream()
                        .collect(Collectors.toMap(OrderItemRepository.LineCount::getOrderId, Function.identity()));
        var content = result.getContent().stream().map(order -> {
            var count = counts.get(order.getId());
            return mapper.summary(order, count == null ? 0L : count.getLines(), count == null ? 0L : count.getBowls());
        }).toList();
        return new OrderPageResponse(content, page, size, result.getTotalElements(), result.getTotalPages());
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_ORDER_READ)
    public OrderDetailResponse getDetail(UUID id) {
        Order order = orders.findWithDetailsById(id).orElseThrow(OrderService::missing);
        if (scope.current().isPresent() && !staffMaySee(order)) throw missing();
        Map<UUID, List<OrderItemAllocation>> byLine = allocations.findDetailsByOrderId(id).stream()
                .collect(Collectors.groupingBy(a -> a.getOrderItem().getId()));
        var payments = paymentRepository.findByOrderIdOrderByCreatedAtAscIdAsc(id).stream().map(paymentMapper::summary).toList();
        // Refund details (transfer reference) are payment data: only REFUND_READ holders see them (STAFF reads orders, not payments).
        var refunds = canReadRefunds() ? paymentRepository.findByOrderIdAndStatusOrderByRefundedAtAscIdAsc(id, PaymentStatus.REFUNDED).stream()
                .map(paymentMapper::orderRefund).toList() : List.<OrderRefundResponse>of();
        return mapper.detail(order, byLine, payments, refunds);
    }

    /** Issue #136: a jammed order of a machine in scope, or one the caller handed over by hand. */
    private boolean staffMaySee(Order order) {
        if (!scope.allows(order.getMachine().getId())) return false;
        if (order.getStatus() == OrderStatus.DISPENSE_FAILED) return true;
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return order.isDeliveredManually() && order.getDeliveredManuallyBy() != null && authentication != null
                && authentication.getPrincipal() instanceof com.fruitmachine.backend.security.user.AuthenticatedUser user
                && order.getDeliveredManuallyBy().getId().equals(user.getId());
    }

    private static boolean canReadRefunds() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getAuthorities().stream()
                .anyMatch(authority -> Permissions.REFUND_READ.equals(authority.getAuthority()));
    }

    private KioskPaymentResponse currentPayment(Order order) {
        return paymentRepository.findTopByOrderIdOrderByCreatedAtDescIdDesc(order.getId()).map(paymentMapper::kiosk).orElse(null);
    }

    private String newOrderCode() {
        for (int attempt = 0; attempt < MAX_CODE_ATTEMPTS; attempt++) {
            String code = codes.generate();
            if (!orders.existsByOrderCode(code)) return code;
        }
        // The UNIQUE constraint remains the final guard; this only avoids a pointless insert.
        throw new ConflictException("Could not allocate a unique order code");
    }

    private PageRequest pageRequest(int page, int size, String input) {
        if (page < 0 || size < 1 || size > 100) throw new BadRequestException("Page must be nonnegative and size between 1 and 100");
        String[] parts = (input == null ? "createdAt,desc" : input).split(",", -1);
        if (parts.length > 2 || !SORT_FIELDS.contains(parts[0])
                || (parts.length == 2 && !Set.of("asc", "desc").contains(parts[1].toLowerCase(Locale.ROOT)))) {
            throw new BadRequestException("Invalid order sort");
        }
        Sort.Direction direction = parts.length == 2 && parts[1].equalsIgnoreCase("desc") ? Sort.Direction.DESC : Sort.Direction.ASC;
        return PageRequest.of(page, size, Sort.by(direction, parts[0]).and(Sort.by("id")));
    }

    private static ResourceNotFoundException missing() {
        return new ResourceNotFoundException("Order not found");
    }
}
