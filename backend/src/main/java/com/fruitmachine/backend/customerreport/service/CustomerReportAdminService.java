package com.fruitmachine.backend.customerreport.service;

import com.fruitmachine.backend.customerreport.dto.ReportBankResponse;
import com.fruitmachine.backend.customerreport.dto.ReportSlotResponse;
import com.fruitmachine.backend.customerreport.dto.SameBatchReportsResponse;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.common.time.BusinessCalendar;
import com.fruitmachine.backend.customerreport.dto.*;
import com.fruitmachine.backend.customerreport.entity.CustomerReport;
import com.fruitmachine.backend.customerreport.entity.CustomerReportPhoto;
import com.fruitmachine.backend.media.entity.MediaFile;
import com.fruitmachine.backend.customerreport.enums.ReportResolution;
import com.fruitmachine.backend.customerreport.enums.ReportStatus;
import com.fruitmachine.backend.customerreport.enums.ReportType;
import com.fruitmachine.backend.customerreport.enums.ReportVerdict;
import com.fruitmachine.backend.customerreport.repository.CustomerReportPhotoRepository;
import com.fruitmachine.backend.customerreport.repository.CustomerReportRepository;
import com.fruitmachine.backend.order.enums.OrderStatus;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.enums.WorkOrderSource;
import com.fruitmachine.backend.workorder.repository.WorkOrderRepository;
import com.fruitmachine.backend.workorder.service.WorkOrderService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.JoinType;
import jakarta.validation.Valid;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/**
 * Administrator side of customer reports (issue #74 §5). Holders of CUSTOMER_REPORT_MANAGE see every report with full contact data;
 * others (STAFF) see only reports linked to work orders assigned to them, contact masked, and any other report is 404.
 */
@Service
@Validated
@RequiredArgsConstructor
public class CustomerReportAdminService {
    public static final String FINAL = "REPORT_ALREADY_CLOSED";
    public static final String NOT_NEW = "REPORT_NOT_NEW";
    public static final String FOLLOW_UP = "REPORT_IS_FOLLOW_UP";
    /** Issue #134 (X6c): the report's order failed to dispense, is paid and not refunded: it is closed by recording the refund. */
    public static final String REFUND_REQUIRED = "REFUND_REQUIRED";
    public static final String AUDIT_REVIEWED = "CUSTOMER_REPORT_REVIEWED";
    public static final String AUDIT_RESOLVED = "CUSTOMER_REPORT_RESOLVED";
    public static final String AUDIT_REJECTED = "CUSTOMER_REPORT_REJECTED";
    private static final int MAX_PAGE_SIZE = 100;
    private static final java.time.Duration SAME_BATCH_WINDOW = java.time.Duration.ofDays(7);
    private static final int SAME_BATCH_MAX = 20;

    private final CustomerReportRepository reports;
    private final CustomerReportPhotoRepository photos;
    private final com.fruitmachine.backend.media.repository.MediaFileRepository mediaFiles;
    private final com.fruitmachine.backend.media.service.MediaService media;
    private final EntityManager entityManager;
    private final BusinessCalendar calendar;
    private final ReportAudit audit;
    private final ReportBankCipher bankCipher;
    private final Clock clock;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final WorkOrderRepository workOrders;
    private final WorkOrderService workOrderService;

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_CUSTOMER_REPORT_READ)
    public CustomerReportPageResponse list(ReportStatus status, ReportType type, ReportVerdict verdict, ReportResolution resolution, UUID machineId, LocalDate from, LocalDate to,
            Boolean hasOrder, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) throw new BadRequestException("page must be >= 0 and size 1..100");
        if (from != null && to != null && to.isBefore(from)) throw new BadRequestException("to must not be before from");
        List<Specification<CustomerReport>> filters = new ArrayList<>();
        // Issue #113: a follow-up is shown under its report.
        filters.add((r, q, cb) -> cb.isNull(r.get("parentReportId")));
        if (status != null) filters.add((r, q, cb) -> cb.equal(r.get("status"), status));
        if (type != null) filters.add((r, q, cb) -> cb.equal(r.get("type"), type));
        if (verdict != null) filters.add((r, q, cb) -> cb.equal(r.get("verdict"), verdict));
        if (resolution != null) filters.add((r, q, cb) -> cb.equal(r.get("resolution"), resolution));
        if (machineId != null) filters.add((r, q, cb) -> cb.equal(r.get("machineId"), machineId));
        if (from != null) filters.add((r, q, cb) -> cb.greaterThanOrEqualTo(r.get("createdAt"), calendar.dayStart(from)));
        if (to != null) filters.add((r, q, cb) -> cb.lessThan(r.get("createdAt"), calendar.dayEnd(to)));
        if (hasOrder != null) filters.add((r, q, cb) -> hasOrder ? cb.isNotNull(r.get("orderId")) : cb.isNull(r.get("orderId")));
        if (!manager()) {
            UUID me = ReportAudit.actorId();
            filters.add((r, q, cb) -> cb.equal(r.join("workOrder", JoinType.INNER).get("assignee").get("id"), me));
        }
        var result = reports.findAll(Specification.allOf(filters),
                PageRequest.of(page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))));
        Map<UUID, Long> followUps = result.isEmpty() ? Map.of() : reports.countFollowUps(result.getContent().stream().map(CustomerReport::getId).toList()).stream()
                .collect(Collectors.toMap(CustomerReportRepository.FollowUpCount::getParentId, CustomerReportRepository.FollowUpCount::getTotal));
        boolean full = false; // lists always mask contact data
        var content = result.getContent().stream().map(r -> new CustomerReportSummaryResponse(r.getId(), r.getCode(), r.getType(), r.getStatus(),
                r.getVerdict(), r.getMachineId(), r.getMachine().getCode(), r.getOrderCodeInput(), r.getOrderId(), ReportSupport.contact(r, full),
                workOrder(r), r.getResolution(), r.getCreatedAt(), r.getResolvedAt(), followUps.getOrDefault(r.getId(), 0L), bank(r, false),
                com.fruitmachine.backend.common.error.Versions.of(r.getVersion()))).toList();
        return new CustomerReportPageResponse(content, page, size, result.getTotalElements(), result.getTotalPages());
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_CUSTOMER_REPORT_READ)
    public CustomerReportDetailResponse get(UUID id) {
        return detail(visible(id));
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_CUSTOMER_REPORT_READ)
    public PhotoContent photo(UUID id, UUID photoId) {
        visible(id);
        CustomerReportPhoto photo = photos.findByIdAndReportId(photoId, id).orElseThrow(() -> new ResourceNotFoundException("Photo not found"));
        // Issue #80: blob photos are read through a short-lived signed URL; rows not moved yet are still streamed from the database.
        if (photo.getMediaId() != null) {
            MediaFile file = mediaFiles.findById(photo.getMediaId()).orElseThrow(() -> new ResourceNotFoundException("Photo not found"));
            return new PhotoContent(media.signedUrl(file), null, null);
        }
        return new PhotoContent(null, photo.getContentType(), photo.getData());
    }

    /** Either a redirect to a signed URL or the bytes of a legacy row. */
    public record PhotoContent(String signedUrl, String contentType, byte[] data) {
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_CUSTOMER_REPORT_MANAGE)
    public CustomerReportDetailResponse review(UUID id) {
        return review(id, null);
    }

    /** Issue #166: {@code version} from ?version= (null: no check). */
    @Transactional
    @PreAuthorize(Permissions.HAS_CUSTOMER_REPORT_MANAGE)
    public CustomerReportDetailResponse review(UUID id, Long version) {
        CustomerReport report = lock(id);
        com.fruitmachine.backend.common.error.Versions.require(version, com.fruitmachine.backend.common.error.Versions.of(report.getVersion()));
        requireOpen(report);
        if (report.getStatus() != ReportStatus.NEW) throw conflict(NOT_NEW, "only a NEW report can be taken into review");
        ReportStatus before = report.getStatus();
        report.setStatus(ReportStatus.IN_REVIEW);
        for (CustomerReport followUp : openFollowUps(report)) followUp.setStatus(ReportStatus.IN_REVIEW);
        reports.flush();
        audit.write(AUDIT_REVIEWED, "CustomerReport", report.getId(), state(before, null), state(report.getStatus(), null));
        changed(report);
        return reload(id);
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_CUSTOMER_REPORT_MANAGE)
    public CustomerReportDetailResponse resolve(UUID id, @Valid ReportDecisionRequest request) {
        // Issue #134 (X6c): "Đã hoàn tiền" only from a recorded refund.
        if (request.resolution() == ReportResolution.REFUNDED)
            throw new BadRequestException("Request validation failed", Map.of("resolution", "ghi nhận hoàn tiền bằng POST /customer-reports/{id}/confirm-refund"));
        close(id, request, ReportResolution.RESOLVE, ReportStatus.RESOLVED, AUDIT_RESOLVED);
        return reload(id);
    }

    /** Issue #134 (X6c): the order failed to dispense, was paid (a SUCCESS payment, not refunded) and the bowl was not handed over. */
    private boolean awaitsRefund(UUID orderId) {
        if (orderId == null) return false;
        return entityManager.createQuery("select count(o) from Order o where o.id = :id and o.status = :failed and o.deliveredManually = false "
                        + "and exists (select p.id from Payment p where p.order.id = o.id and p.status = :paid)", Long.class)
                .setParameter("id", orderId).setParameter("failed", com.fruitmachine.backend.order.enums.OrderStatus.DISPENSE_FAILED)
                .setParameter("paid", com.fruitmachine.backend.payment.enums.PaymentStatus.SUCCESS).getSingleResult() > 0;
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_CUSTOMER_REPORT_MANAGE)
    public CustomerReportDetailResponse reject(UUID id, @Valid ReportDecisionRequest request) {
        if (request.note() == null) throw new BadRequestException("Request validation failed", Map.of("note", "note is required to reject a report"));
        // The work order before the report, as a refund does.
        WorkOrder workOrder = reports.findWorkOrderIdById(id).flatMap(workOrders::findForUpdateById).orElse(null);
        CustomerReport report = close(id, request, ReportResolution.REJECT, ReportStatus.REJECTED, AUDIT_REJECTED);
        // Issue #197 (RPT-1): nobody needs to go to the machine for it any more, unless another report or an alert still does.
        if (workOrder != null && workOrder.getSource() == WorkOrderSource.CUSTOMER_REPORT
                && !reports.existsByWorkOrderIdAndStatusIn(workOrder.getId(), ReportStatus.OPEN))
            workOrderService.cancelNotStarted(workOrder, audit.actor(), "Phản ánh " + report.getCode() + " bị từ chối: " + request.note());
        return reload(id);
    }

    /** Issue #72 link: a recorded refund closes the open reports of that order as REFUNDED by the refunding administrator. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public int closeForRefund(UUID orderId, User actor, String note) {
        return closeForOrder(orderId, actor, note, ReportResolution.REFUNDED);
    }

    /** Issue #116: the customer has the bowl: the open reports of the order are closed by whoever handed it over. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public int closeForHandOver(UUID orderId, User actor) {
        return closeForOrder(orderId, actor, "Đã giao tay hộp bị kẹt cho khách", ReportResolution.DELIVERED_MANUALLY);
    }

    private int closeForOrder(UUID orderId, User actor, String note, ReportResolution resolution) {
        int closed = 0;
        for (CustomerReport report : reports.findForUpdateByOrderIdAndStatusIn(orderId, ReportStatus.OPEN)) {
            ReportStatus before = report.getStatus();
            applyToAll(report, ReportStatus.RESOLVED, resolution, note, actor);
            audit.write(actor, AUDIT_RESOLVED, "CustomerReport", report.getId(), state(before, null), state(report.getStatus(), resolution));
            closed++;
        }
        reports.flush();
        return closed;
    }

    private CustomerReport close(UUID id, ReportDecisionRequest request, Set<ReportResolution> allowed, ReportStatus target, String action) {
        if (!allowed.contains(request.resolution()))
            throw new BadRequestException("resolution must be one of " + allowed.stream().map(Enum::name).sorted().toList());
        CustomerReport report = lock(id);
        com.fruitmachine.backend.common.error.Versions.require(request.version(), com.fruitmachine.backend.common.error.Versions.of(report.getVersion()));
        requireOpen(report);
        if (target == ReportStatus.RESOLVED && awaitsRefund(report.getOrderId()))
            throw new com.fruitmachine.backend.common.exception.ConflictException(REFUND_REQUIRED + ": the order failed to dispense and is paid; record the "
                    + "refund (POST /customer-reports/" + id + "/confirm-refund) to close the report");
        ReportStatus before = report.getStatus();
        applyToAll(report, target, request.resolution(), request.note(), audit.actor());
        reports.flush();
        audit.write(action, "CustomerReport", report.getId(), state(before, null), state(target, request.resolution()));
        return report;
    }

    /** Issue #113: one decision for the report and everything added to it. */
    private void applyToAll(CustomerReport report, ReportStatus target, ReportResolution resolution, String note, User actor) {
        apply(report, target, resolution, note, actor);
        for (CustomerReport followUp : openFollowUps(report)) apply(followUp, target, resolution, note, actor);
        changed(report);
        // Issue #185: a decided report no longer makes its order a refund candidate.
        if (report.getOrderId() != null) events.publishEvent(DataChangedEvent.of(RealtimeTopic.REFUND, report.getOrderId(), report.getMachineId()));
    }

    /** Issue #185: open screens reload the report (its follow-ups are shown under it). */
    private void changed(CustomerReport report) {
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.CUSTOMER_REPORT, report.getId(), report.getMachineId()));
    }

    /** Read after the report row is locked: a new follow-up needs that lock, so none can be missed. */
    private List<CustomerReport> openFollowUps(CustomerReport report) {
        return reports.findByParentReportIdOrderByCreatedAtAscIdAsc(report.getId()).stream().filter(r -> r.getStatus().open()).toList();
    }

    private void apply(CustomerReport report, ReportStatus target, ReportResolution resolution, String note, User actor) {
        report.setStatus(target);
        report.setResolution(resolution);
        report.setResolutionNote(note);
        report.setResolvedBy(actor);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        report.setResolvedAt(report.getCreatedAt() != null && now.isBefore(report.getCreatedAt()) ? report.getCreatedAt() : now);
    }

    private CustomerReport lock(UUID id) {
        CustomerReport report = reports.findForUpdateById(id).orElseThrow(CustomerReportAdminService::missing);
        if (report.getParentReportId() != null)
            throw conflict(FOLLOW_UP, "the report was added to another report of the same order; decide that one (parentReportId " + report.getParentReportId() + ")");
        return report;
    }

    private static void requireOpen(CustomerReport report) {
        if (!report.getStatus().open()) throw conflict(FINAL, "the report is already " + report.getStatus());
    }

    private CustomerReportDetailResponse reload(UUID id) {
        entityManager.flush();
        entityManager.clear();
        return detail(reports.findDetailsById(id).orElseThrow());
    }

    private CustomerReport visible(UUID id) {
        CustomerReport report = reports.findDetailsById(id).orElseThrow(CustomerReportAdminService::missing);
        if (manager()) return report;
        var workOrder = report.getWorkOrder();
        if (workOrder == null || workOrder.getAssignee() == null || !workOrder.getAssignee().getId().equals(ReportAudit.actorId())) throw missing();
        return report;
    }

    private CustomerReportDetailResponse detail(CustomerReport report) {
        ReportOrderResponse order = null;
        if (report.getOrderId() != null) {
            Object[] row = entityManager.createQuery("select o.orderCode, o.status from Order o where o.id = :id", Object[].class)
                    .setParameter("id", report.getOrderId()).getSingleResult();
            order = new ReportOrderResponse(report.getOrderId(), (String) row[0], (OrderStatus) row[1]);
        }
        ReportBatchResponse batch = null;
        if (report.getBatchId() != null) {
            Object[] row = entityManager.createQuery("select b.batchCode, p.name, b.expiresAt, p.id, b.saleBlocked from ProductBatch b join b.product p where b.id = :id", Object[].class)
                    .setParameter("id", report.getBatchId()).getSingleResult();
            batch = new ReportBatchResponse(report.getBatchId(), (String) row[0], (String) row[1], (Instant) row[2], (UUID) row[3], (Boolean) row[4]);
        }
        List<CustomerReport> followUps = reports.findByParentReportIdOrderByCreatedAtAscIdAsc(report.getId());
        Map<UUID, List<ReportPhotoResponse>> photoLists = photos.findInfoByReportIds(Stream.concat(Stream.of(report), followUps.stream()).map(CustomerReport::getId).toList())
                .stream().collect(Collectors.groupingBy(CustomerReportPhotoRepository.PhotoInfo::getReportId, Collectors.mapping(p -> new ReportPhotoResponse(p.getId(),
                        p.getContentType(), p.getSizeBytes(), media.signedUrl(p.getThumbnailBlobName()), media.signedUrl(p.getBlobName())), Collectors.toList())));
        var by = report.getResolvedBy();
        var machine = report.getMachine();
        return new CustomerReportDetailResponse(report.getId(), report.getCode(), report.getType(), report.getStatus(), report.getVerdict(),
                report.getMachineId(), machine.getCode(), machine.getName(), report.getDescription(), report.getOrderCodeInput(), order, batch,
                ReportSupport.contact(report, manager()), photoLists.getOrDefault(report.getId(), List.of()), workOrder(report), report.getResolution(), report.getResolutionNote(),
                by == null ? null : new ReportActorResponse(by.getId(), by.getFullName()), report.getResolvedAt(), report.getCreatedAt(), report.getUpdatedAt(),
                report.getParentReportId(), followUps.stream().map(f -> new ReportFollowUpResponse(f.getId(), f.getCode(), f.getType(), f.getVerdict(), f.getDescription(),
                        ReportSupport.contact(f, manager()), photoLists.getOrDefault(f.getId(), List.of()), f.getCreatedAt(), bank(f, has(Permissions.PAYMENT_REFUND)))).toList(),
                report.getForm(), slot(report.getSlotId()), bank(report, has(Permissions.PAYMENT_REFUND)), report.getBankPurgedAt(), sameBatch(report),
                com.fruitmachine.backend.common.error.Versions.of(report.getVersion()));
    }

    /** Issue #114: for actions on a report that live in another service (ReportActionService). */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public CustomerReportDetailResponse afterAction(UUID id) {
        return reload(id);
    }

    private ReportBankResponse bank(CustomerReport report, boolean full) {
        return bankCipher.view(report.getBankName(), report.getBankAccountNumberEnc(), report.getBankAccountLast4(), report.getBankAccountHolderEnc(), full);
    }

    private ReportSlotResponse slot(UUID slotId) {
        return slotId == null ? null : new ReportSlotResponse(slotId, entityManager.createQuery("select s.slotCode from MachineSlot s where s.id = :id", String.class)
                .setParameter("id", slotId).getSingleResult());
    }

    /** Issue #114: what other customers say about the batch; later submissions for the same order do not count. */
    private SameBatchReportsResponse sameBatch(CustomerReport report) {
        if (report.getBatchId() == null) return null;
        Instant since = clock.instant().minus(SAME_BATCH_WINDOW);
        String where = " from CustomerReport r where r.batchId = :batch and r.orderId <> :order and r.createdAt > :since";
        Long count = entityManager.createQuery("select count(r)" + where, Long.class).setParameter("batch", report.getBatchId())
                .setParameter("order", report.getOrderId()).setParameter("since", since).getSingleResult();
        var rows = entityManager.createQuery("select r" + where + " order by r.createdAt desc, r.id", CustomerReport.class).setParameter("batch", report.getBatchId())
                .setParameter("order", report.getOrderId()).setParameter("since", since).setMaxResults(SAME_BATCH_MAX).getResultList();
        return new SameBatchReportsResponse(count, rows.stream().map(r -> new SameBatchReportsResponse.SameBatchReport(r.getId(), r.getCode(), r.getType(),
                r.getStatus(), r.getOrderCodeInput(), r.getCreatedAt())).toList());
    }

    private static ReportWorkOrderResponse workOrder(CustomerReport report) {
        var w = report.getWorkOrder();
        return w == null ? null : new ReportWorkOrderResponse(w.getId(), w.getCode(), w.getStatus());
    }

    private static ObjectNode state(ReportStatus status, ReportResolution resolution) {
        ObjectNode node = JsonNodeFactory.instance.objectNode().put("status", status.name());
        if (resolution != null) node.put("resolution", resolution.name());
        return node;
    }

    private static boolean manager() {
        return has(Permissions.CUSTOMER_REPORT_MANAGE);
    }

    private static boolean has(String permission) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getAuthorities().stream()
                .anyMatch(a -> permission.equals(a.getAuthority()));
    }

    private static ResourceNotFoundException missing() {
        return new ResourceNotFoundException("Customer report not found");
    }

    private static ConflictException conflict(String code, String message) {
        return new ConflictException(code + ": " + message);
    }
}
