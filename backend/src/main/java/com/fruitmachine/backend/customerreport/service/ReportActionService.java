package com.fruitmachine.backend.customerreport.service;

import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.customerreport.dto.BatchCheckResponse;
import com.fruitmachine.backend.customerreport.dto.CheckBatchRequest;
import com.fruitmachine.backend.customerreport.dto.ConfirmRefundRequest;
import com.fruitmachine.backend.customerreport.dto.CustomerReportDetailResponse;
import com.fruitmachine.backend.customerreport.entity.CustomerReport;
import com.fruitmachine.backend.customerreport.enums.ReportResolution;
import com.fruitmachine.backend.customerreport.enums.ReportType;
import com.fruitmachine.backend.customerreport.repository.CustomerReportRepository;
import com.fruitmachine.backend.inventory.service.InventoryLoader;
import com.fruitmachine.backend.order.enums.OrderStatus;
import com.fruitmachine.backend.payment.enums.PaymentStatus;
import com.fruitmachine.backend.payment.enums.RefundReason;
import com.fruitmachine.backend.payment.refund.dto.RefundPaymentRequest;
import com.fruitmachine.backend.payment.refund.service.RefundService;
import com.fruitmachine.backend.product.batch.mapper.ProductBatchMapper;
import com.fruitmachine.backend.product.batch.service.ProductBatchService;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.workorder.enums.WorkOrderPriority;
import com.fruitmachine.backend.workorder.enums.WorkOrderSource;
import com.fruitmachine.backend.workorder.enums.WorkOrderType;
import com.fruitmachine.backend.workorder.service.WorkOrderService;
import com.fruitmachine.backend.workorder.service.WorkOrderTaskHooks;
import jakarta.persistence.EntityManager;
import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/** Issue #114: what an Admin does about a report beyond deciding it: records the refund, or takes the batch off sale and recalls it. */
@Service
@Validated
@RequiredArgsConstructor
public class ReportActionService {
    public static final String NO_ORDER = "REPORT_HAS_NO_ORDER";
    public static final String NO_BATCH = "REPORT_HAS_NO_BATCH";

    private final CustomerReportRepository reports;
    private final CustomerReportAdminService admin;
    private final RefundService refunds;
    private final ProductBatchService batches;
    private final ProductBatchMapper batchMapper;
    private final WorkOrderService workOrders;
    private final WorkOrderTaskHooks tasks;
    private final EntityManager entityManager;

    /**
     * Records the refund the administrator already transferred, through RefundService (its rules, locks, audit row and 409s); that closes every
     * open report of the order as REFUNDED. The report row is not locked before the order (lock order of the refund).
     */
    @Transactional
    @PreAuthorize(Permissions.HAS_PAYMENT_REFUND)
    public CustomerReportDetailResponse confirmRefund(UUID id, @Valid ConfirmRefundRequest request) {
        CustomerReport report = reports.findById(id).orElseThrow(ReportActionService::missing);
        // Issue #166: a later change still fails the refund's own write of the report (409 CONCURRENT_UPDATE).
        com.fruitmachine.backend.common.error.Versions.require(request.version(), com.fruitmachine.backend.common.error.Versions.of(report.getVersion()));
        if (report.getParentReportId() != null)
            throw conflict(CustomerReportAdminService.FOLLOW_UP, "the report was added to another report of the same order; refund that one (parentReportId "
                    + report.getParentReportId() + ")");
        if (report.getOrderId() == null) throw conflict(NO_ORDER, "only a report about an order can be refunded");
        if (!report.getStatus().open()) throw conflict(CustomerReportAdminService.FINAL, "the report is already " + report.getStatus());
        OrderStatus order = entityManager.createQuery("select o.status from Order o where o.id = :id", OrderStatus.class).setParameter("id", report.getOrderId())
                .getSingleResult();
        // The payment that paid the order: the first money that arrived (RefundService.isPayingPayment).
        List<UUID> payments = entityManager.createQuery("select p.id from Payment p where p.order.id = :order and p.status in (:paid) order by p.paidAt asc nulls last, p.id",
                UUID.class).setParameter("order", report.getOrderId()).setParameter("paid", List.of(PaymentStatus.SUCCESS, PaymentStatus.REFUNDED)).setMaxResults(1).getResultList();
        if (payments.isEmpty()) throw conflict(RefundService.NOT_REFUNDABLE, "the order was never paid");
        RefundReason reason = reason(report.getType(), order);
        String note = request.note() == null && reason == RefundReason.OTHER ? "Khách báo không nhận được hàng, báo cáo " + report.getCode() : request.note();
        refunds.refund(payments.getFirst(), new RefundPaymentRequest(reason, request.transferReference(), note, null));
        CustomerReportDetailResponse detail = admin.afterAction(id);
        // Someone decided the report otherwise at the same moment: nothing is recorded.
        if (detail.resolution() != ReportResolution.REFUNDED) throw conflict(CustomerReportAdminService.FINAL, "the report is already " + detail.status());
        return detail;
    }

    /** The reason RefundService accepts for the state of the order. */
    private static RefundReason reason(ReportType type, OrderStatus order) {
        if (order == OrderStatus.DISPENSE_FAILED) return RefundReason.DISPENSE_FAILED;
        if (order == OrderStatus.CANCELLED) return RefundReason.LATE_PAYMENT;
        return switch (type) {
            case WRONG_ITEM -> RefundReason.WRONG_ITEM;
            case SPOILED_FRUIT -> RefundReason.SPOILED_FRUIT;
            // The machine reported the bowl as delivered, the customer says otherwise and the Admin agrees.
            default -> RefundReason.OTHER;
        };
    }

    /** The batch of the reported bowl goes off sale, and every machine that holds bowls of it gets a work order to empty those columns. */
    @Transactional
    @PreAuthorize(Permissions.HAS_CUSTOMER_REPORT_MANAGE)
    public BatchCheckResponse checkBatch(UUID id, @Valid CheckBatchRequest request) {
        CustomerReport report = reports.findById(id).orElseThrow(ReportActionService::missing);
        com.fruitmachine.backend.common.error.Versions.require(request.version(), com.fruitmachine.backend.common.error.Versions.of(report.getVersion()));
        if (report.getBatchId() == null) throw conflict(NO_BATCH, "the report is not tied to a batch");
        var batch = batches.blockSale(report.getBatchId(), request.reason());
        List<Object[]> holding = entityManager.createQuery("select distinct m.id, m.code, s.id, s.slotCode from InventoryItem i join i.slot s join s.machine m"
                + " where i.batch.id = :batch and i.status in (:present) order by m.id, s.slotCode", Object[].class)
                .setParameter("batch", batch.getId()).setParameter("present", InventoryLoader.PHYSICAL).getResultList();
        Map<UUID, List<Object[]>> byMachine = new LinkedHashMap<>();
        for (Object[] row : holding) byMachine.computeIfAbsent((UUID) row[0], machine -> new ArrayList<>()).add(row);
        List<BatchCheckResponse.RecallWorkOrder> created = new ArrayList<>();
        byMachine.forEach((machineId, slots) -> {
            List<String> codes = slots.stream().map(row -> (String) row[3]).toList();
            // Issue #168 (FLOW-4e): taking bowls of a blocked batch out is an incident (REMOVE_DAMAGED, BATCH_BLOCKED).
            var order = workOrders.createBySystem(WorkOrderType.INCIDENT, WorkOrderSource.CUSTOMER_REPORT, machineId, "Thu hồi lô " + batch.getBatchCode(),
                    "Tạm ngừng bán lô " + batch.getBatchCode() + " (" + report.getCode() + "): lấy hết hộp của lô này ở ngăn " + String.join(", ", codes)
                            + ". Lý do: " + request.reason(), WorkOrderPriority.HIGH, null, List.of());
            tasks.recallBatch(order, slots.stream().map(row -> (UUID) row[2]).toList(), "Lấy hộp của lô " + batch.getBatchCode());
            created.add(new BatchCheckResponse.RecallWorkOrder(order.getId(), order.getCode(), machineId, (String) slots.getFirst()[1], codes));
        });
        return new BatchCheckResponse(batchMapper.toResponse(batch), created);
    }

    private static ResourceNotFoundException missing() {
        return new ResourceNotFoundException("Customer report not found");
    }

    private static ConflictException conflict(String code, String message) {
        return new ConflictException(code + ": " + message);
    }
}
