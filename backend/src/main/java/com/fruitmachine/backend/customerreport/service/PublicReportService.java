package com.fruitmachine.backend.customerreport.service;

import com.fruitmachine.backend.customerreport.dto.OrderReportFormResponse;
import com.fruitmachine.backend.customerreport.dto.OrderReportRequest;
import com.fruitmachine.backend.order.entity.Order;
import java.time.temporal.ChronoUnit;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.Function;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.context.ApplicationEventPublisher;
import com.fruitmachine.backend.payment.refund.event.RefundCandidateCheckEvent;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.notification.service.NotificationPublisher;
import com.fruitmachine.backend.notification.service.NotificationRequest;
import com.fruitmachine.backend.notification.enums.NotificationTargetType;
import com.fruitmachine.backend.notification.enums.NotificationType;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.customerreport.dto.PublicReportRequest;
import com.fruitmachine.backend.customerreport.dto.ReportFormResponse;
import com.fruitmachine.backend.customerreport.dto.ReportSubmittedResponse;
import com.fruitmachine.backend.customerreport.entity.CustomerReport;
import com.fruitmachine.backend.customerreport.entity.CustomerReportPhoto;
import com.fruitmachine.backend.customerreport.enums.ReportStatus;
import com.fruitmachine.backend.customerreport.enums.ReportType;
import com.fruitmachine.backend.customerreport.repository.CustomerReportPhotoRepository;
import com.fruitmachine.backend.media.entity.MediaFile;
import com.fruitmachine.backend.media.enums.MediaKind;
import com.fruitmachine.backend.media.service.ImageProcessor;
import com.fruitmachine.backend.media.service.MediaService;
import com.fruitmachine.backend.customerreport.repository.CustomerReportRepository;
import com.fruitmachine.backend.machine.entity.Machine;
import com.fruitmachine.backend.machine.enums.MachineStatus;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.enums.WorkOrderPriority;
import com.fruitmachine.backend.workorder.enums.WorkOrderSource;
import com.fruitmachine.backend.workorder.enums.WorkOrderStatus;
import com.fruitmachine.backend.workorder.enums.WorkOrderType;
import com.fruitmachine.backend.workorder.repository.WorkOrderRepository;
import com.fruitmachine.backend.workorder.service.WorkOrderService;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Public customer reports (issue #74, WF-02): no authentication; the machine comes from its report token. Every accepted submission
 * gets the same response shape, whatever the order state. Contact data never reaches work orders, notifications or logs.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PublicReportService {
    public static final String ACCEPTED_MESSAGE = "Đã ghi nhận phản ánh của bạn. Chúng tôi sẽ liên hệ nếu cần thêm thông tin.";
    static final Pattern ORDER_CODE = Pattern.compile("^ORD-\\d{8}-[0-9A-Z]{8}$");
    static final Pattern PHONE = Pattern.compile("^(0|\\+84)[0-9]{9,10}$");
    static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}&&[^\\n]]");
    private static final Pattern TOKEN = Pattern.compile("^[A-Za-z0-9_-]{22,32}$");
    private static final Duration DUE_AFTER = Duration.ofHours(24);
    public static final int MAX_PHOTOS = 3;
    public static final String AUDIT_FOLLOW_UP = "CUSTOMER_REPORT_FOLLOW_UP";
    /** "FVR": advisory lock class of the submissions of one order. */
    private static final int ORDER_REPORTS = 0x465652;
    /** Input limit of one public photo (issue #74); the stored image is re-encoded and at most 1600 px (issue #80). */
    public static final int MAX_PHOTO_BYTES = 2 * 1024 * 1024;

    private final EntityManager entityManager;
    private final CustomerReportRepository reports;
    private final CustomerReportPhotoRepository photos;
    private final ReportOrderVerifier verifier;
    private final ImageProcessor images;
    private final MediaService media;
    private final ReportSupport support;
    private final WorkOrderService workOrderService;
    private final WorkOrderRepository workOrders;
    private final Clock clock;
    private final NotificationPublisher notifications;
    private final ApplicationEventPublisher events;
    private final OrderReportLinks orderLinks;
    private final ReportAudit audit;
    private final JdbcTemplate jdbc;

    @Transactional(readOnly = true)
    public ReportFormResponse form(String token) {
        Machine machine = machineByToken(token);
        return new ReportFormResponse(machine.getName(), machine.getCode(), Arrays.asList(ReportType.values()), MAX_PHOTOS,
                MAX_PHOTO_BYTES);
    }

    /** Issue #113: the form of one order, with the order shown read-only. */
    @Transactional(readOnly = true)
    public OrderReportFormResponse orderForm(String orderToken) {
        Order order = orderLinks.require(orderToken);
        String product = order.getItems().stream().map(item -> item.getProduct().getName()).sorted().findFirst().orElse(null);
        Map<ReportType, List<String>> required = new EnumMap<>(ReportType.class);
        for (ReportType type : ReportType.values()) {
            List<String> fields = new ArrayList<>();
            if (type != ReportType.PAID_NOT_RECEIVED) fields.add("description");
            if (type.needsContact()) fields.add("contact");
            fields.add("consent");
            required.put(type, fields);
        }
        return new OrderReportFormResponse("ORDER", order.getMachine().getName(), order.getMachine().getCode(), order.getOrderCode(), product,
                order.getTotalAmount().longValueExact(), order.getCreatedAt(), OrderReportLinks.expiresAt(order), Arrays.asList(ReportType.values()), required,
                MAX_PHOTOS, MAX_PHOTO_BYTES);
    }

    /** Issue #113: order and machine come from the link; the verdict is computed from that order whatever the type. */
    @Transactional
    public ReportSubmittedResponse submitForOrder(String orderToken, OrderReportRequest request, List<MultipartFile> files, String clientIp) {
        Order order = orderLinks.require(orderToken);
        return submit(order.getMachine(), request == null ? null : request.withOrder(order.getOrderCode()), files, clientIp,
                input -> verifier.known(input.type(), order.getId(), order.getStatus()));
    }

    @Transactional
    public ReportSubmittedResponse submit(String token, PublicReportRequest request, List<MultipartFile> files, String clientIp) {
        Machine machine = machineByToken(token);
        return submit(machine, request, files, clientIp, input -> verifier.verify(machine.getId(), input.type(), input.orderCode()));
    }

    private ReportSubmittedResponse submit(Machine machine, PublicReportRequest request, List<MultipartFile> files, String clientIp,
            Function<Input, ReportOrderVerifier.Result> verify) {
        if (request == null) throw new BadRequestException("The report part is required");
        // Honeypot: bots fill every field. Pretend success, store nothing.
        if (request.website() != null && !request.website().isBlank()) {
            log.info("Customer report honeypot triggered for machine {}", machine.getCode());
            return new ReportSubmittedResponse(support.randomCode(), ACCEPTED_MESSAGE);
        }
        Input input = validate(request, files);

        ReportOrderVerifier.Result check = verify.apply(input);
        Optional<CustomerReport> open = check.orderId() == null ? Optional.empty() : openReport(check.orderId());
        var report = new CustomerReport();
        report.setCode(support.newCode());
        report.setMachineId(machine.getId());
        report.setType(input.type());
        report.setDescription(input.description());
        report.setOrderCodeInput(input.orderCode());
        report.setOrderId(check.orderId());
        report.setBatchId(check.batchId());
        report.setVerdict(check.verdict());
        report.setContactName(input.contactName());
        report.setContactPhone(input.contactPhone());
        report.setContactEmail(input.contactEmail());
        report.setSourceIpHash(support.hashIp(clientIp));
        open.ifPresent(parent -> {
            report.setParentReportId(parent.getId());
            report.setStatus(parent.getStatus());
            report.setWorkOrderId(parent.getWorkOrderId());
        });
        reports.saveAndFlush(report);
        // Issue #80: private container; a later failure rolls back and deletes the uploaded blobs.
        for (ImageProcessor.ProcessedImage photo : input.photos()) {
            MediaFile stored = media.store(MediaKind.CUSTOMER_REPORT_PHOTO, photo, report.getId(), null);
            var row = new CustomerReportPhoto();
            row.setReportId(report.getId());
            row.setContentType(stored.getContentType());
            row.setSizeBytes(stored.getSizeBytes());
            row.setMediaId(stored.getId());
            photos.save(row);
        }
        photos.flush();
        if (open.isPresent()) {
            followUp(open.get(), report);
            log.info("Customer report {} ({}, {}) added to the open report {} of the same order", report.getCode(), report.getType(), report.getVerdict(),
                    open.get().getCode());
            return new ReportSubmittedResponse(report.getCode(), ACCEPTED_MESSAGE);
        }
        attachWorkOrder(report, machine);
        reports.flush();
        log.info("Customer report {} ({}, {}) stored for machine {} with work order {}", report.getCode(), report.getType(), report.getVerdict(),
                machine.getCode(), report.getWorkOrderId());
        announce(report, machine.getCode());
        return new ReportSubmittedResponse(report.getCode(), ACCEPTED_MESSAGE);
    }

    /**
     * Issue #113: the open report of the order, locked until this submission is stored. The advisory lock serialises the submissions of
     * one order (there may be no row to lock yet) without holding the order row while photos are uploaded.
     */
    private Optional<CustomerReport> openReport(UUID orderId) {
        jdbc.query("SELECT pg_advisory_xact_lock(?, hashtext(?))", (rs, row) -> Boolean.TRUE, ORDER_REPORTS, orderId.toString());
        return reports.findForUpdateByOrderIdAndStatusIn(orderId, ReportStatus.OPEN).stream().findFirst();
    }

    /**
     * A later submission for an order whose report is still open: stored under that report, noted on its work order while that is
     * unfinished. No new work order and no new report notification.
     */
    private void followUp(CustomerReport parent, CustomerReport report) {
        reports.touch(parent.getId(), clock.instant().truncatedTo(ChronoUnit.MICROS));
        audit.writePublic(AUDIT_FOLLOW_UP, "CustomerReport", parent.getId(), JsonNodeFactory.instance.objectNode().put("followUpId", report.getId().toString())
                .put("followUpCode", report.getCode()).put("type", report.getType().name()).put("verdict", report.getVerdict().name()));
        if (parent.getWorkOrderId() != null)
            workOrders.findForUpdateById(parent.getWorkOrderId()).filter(w -> WorkOrderStatus.UNFINISHED.contains(w.getStatus()))
                    .ifPresent(w -> join(report, w, "Another customer report for the same order: " + report.getCode()));
        // What the order is owed may have changed since the first submission; a candidate is told once per order.
        events.publishEvent(new RefundCandidateCheckEvent(report.getOrderId()));
    }

    /**
     * MACHINE_FAULT / OTHER while an unfinished customer-report INCIDENT work order exists for the machine -> that one. Otherwise a new INCIDENT work
     * order, announced by the work order notifier to every WORK_ORDER_MANAGE holder.
     */
    private void attachWorkOrder(CustomerReport report, Machine machine) {
        if (report.getType() == ReportType.MACHINE_FAULT || report.getType() == ReportType.OTHER) {
            List<UUID> open = entityManager.createQuery("select w.id from WorkOrder w where w.machineId = :machine and w.type = :type"
                    + " and w.source = :source and w.status in (:unfinished) order by w.createdAt, w.id", UUID.class)
                    .setParameter("machine", machine.getId()).setParameter("type", WorkOrderType.INCIDENT).setParameter("source", WorkOrderSource.CUSTOMER_REPORT)
                    .setParameter("unfinished", WorkOrderStatus.UNFINISHED).setMaxResults(1).getResultList();
            Optional<WorkOrder> existing = open.stream().findFirst().flatMap(workOrders::findForUpdateById)
                    .filter(w -> WorkOrderStatus.UNFINISHED.contains(w.getStatus()));
            if (existing.isPresent()) {
                join(report, existing.get(), "New customer report " + report.getCode());
                return;
            }
        }
        WorkOrder created = workOrderService.createBySystem(WorkOrderType.INCIDENT, WorkOrderSource.CUSTOMER_REPORT, machine.getId(),
                "[" + report.getCode() + "] " + report.getType().label(), summary(report), priority(report.getType()),
                clock.instant().plus(DUE_AFTER), List.of());
        report.setWorkOrderId(created.getId());
    }

    /**
     * Issue #106: every new report is told to the CUSTOMER_REPORT_MANAGE holders, also when it joined an existing work order, and may make
     * its order's payment a refund candidate. No contact data and no customer text in the notification.
     */
    private void announce(CustomerReport report, String machineCode) {
        notifications.publish(NotificationRequest.of(NotificationType.CUSTOMER_REPORT, title(report, machineCode),
                        "Báo cáo " + report.getCode() + ", máy " + machineCode + ".")
                .toHoldersOf(Permissions.CUSTOMER_REPORT_MANAGE)
                .severity(report.getType() == ReportType.PAID_NOT_RECEIVED ? AlertSeverity.WARNING : AlertSeverity.INFO)
                .target(NotificationTargetType.CUSTOMER_REPORT, report.getId()).workOrder(report.getWorkOrderId())
                .dedupe("CUSTOMER_REPORT:" + report.getId()));
        if (report.getOrderId() != null) events.publishEvent(new RefundCandidateCheckEvent(report.getOrderId()));
    }

    private static String title(CustomerReport report, String machineCode) {
        String what = switch (report.getType()) {
            case PAID_NOT_RECEIVED -> "Khách báo không nhận hàng";
            case PRODUCT_QUALITY -> "Khách báo chất lượng sản phẩm";
            case MACHINE_FAULT -> "Khách báo máy lỗi";
            case OTHER -> "Khách gửi phản ánh";
        };
        // The order code only when it matched an order: otherwise it is free text typed by the customer.
        return what + " " + (report.getOrderId() != null ? report.getOrderCodeInput() : "máy " + machineCode);
    }

    private void join(CustomerReport report, WorkOrder workOrder, String note) {
        report.setWorkOrderId(workOrder.getId());
        workOrderService.recordSystemNote(workOrder, note, JsonNodeFactory.instance.objectNode().put("customerReportId", report.getId().toString())
                .put("reportCode", report.getCode()).put("type", report.getType().name()).put("verdict", report.getVerdict().name()));
    }

    /** What happened, never who reported it (no contact data). */
    private static String summary(CustomerReport report) {
        var text = new StringBuilder("Customer report ").append(report.getCode()).append(" (").append(report.getType().name()).append(")");
        if (report.getOrderCodeInput() != null) text.append("\nOrder: ").append(report.getOrderCodeInput()).append(" -> ").append(report.getVerdict().name());
        if (report.getDescription() != null) text.append("\n").append(report.getDescription());
        return text.length() > 2000 ? text.substring(0, 2000) : text.toString();
    }

    private static WorkOrderPriority priority(ReportType type) {
        return switch (type) {
            case PAID_NOT_RECEIVED, MACHINE_FAULT -> WorkOrderPriority.HIGH;
            case PRODUCT_QUALITY -> WorkOrderPriority.NORMAL;
            case OTHER -> WorkOrderPriority.LOW;
        };
    }

    private Machine machineByToken(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) throw notFound();
        List<Machine> found = entityManager.createQuery("select m from Machine m where m.reportToken = :token", Machine.class)
                .setParameter("token", token).getResultList();
        if (found.isEmpty() || found.getFirst().getStatus() == MachineStatus.INACTIVE) throw notFound();
        return found.getFirst();
    }

    private static ResourceNotFoundException notFound() {
        return new ResourceNotFoundException("Report form not found");
    }

    record Input(ReportType type, String orderCode, String description, String contactName, String contactPhone, String contactEmail,
            List<ImageProcessor.ProcessedImage> photos) {
    }

    private Input validate(PublicReportRequest request, List<MultipartFile> files) {
        if (request.type() == null) throw invalid("type", "type is required");
        if (!Boolean.TRUE.equals(request.consent())) throw invalid("consent", "consent must be true");
        String orderCode = clean(request.orderCode(), 64);
        if (orderCode != null) {
            orderCode = orderCode.toUpperCase(Locale.ROOT);
            if (!ORDER_CODE.matcher(orderCode).matches()) throw invalid("orderCode", "orderCode must look like ORD-yyyyMMdd-XXXXXXXX");
        }
        if (request.type() == ReportType.PAID_NOT_RECEIVED && orderCode == null) throw invalid("orderCode", "orderCode is required for PAID_NOT_RECEIVED");
        String description = clean(request.description(), Integer.MAX_VALUE);
        if (description != null && description.length() > 1000) throw invalid("description", "description must be at most 1000 characters");
        if (request.type() != ReportType.PAID_NOT_RECEIVED && description == null) throw invalid("description", "description is required");
        String name = clean(request.contactName(), Integer.MAX_VALUE);
        if (name != null && name.length() > 100) throw invalid("contactName", "contactName must be at most 100 characters");
        String phone = clean(request.contactPhone(), Integer.MAX_VALUE);
        if (phone != null && !PHONE.matcher(phone).matches()) throw invalid("contactPhone", "contactPhone must be a Vietnamese phone number");
        String email = clean(request.contactEmail(), Integer.MAX_VALUE);
        if (email != null && (email.length() > 254 || !EMAIL.matcher(email).matches())) throw invalid("contactEmail", "contactEmail is not a valid e-mail address");
        if (request.type().needsContact() && phone == null && email == null)
            throw invalid("contact", "contactPhone or contactEmail is required for " + request.type());

        List<MultipartFile> uploads = files == null ? List.of() : files.stream().filter(f -> f != null && !f.isEmpty()).toList();
        if (uploads.size() > MAX_PHOTOS) throw invalid("photos", "at most 3 photos");
        List<ImageProcessor.ProcessedImage> sanitized = new ArrayList<>();
        for (MultipartFile upload : uploads) {
            if (upload.getSize() > MAX_PHOTO_BYTES) throw invalid("photos", "a photo is larger than 2 MB");
            try {
                sanitized.add(images.process(upload.getBytes(), MAX_PHOTO_BYTES));
            } catch (IOException ex) {
                throw invalid("photos", "a photo could not be read");
            } catch (BadRequestException ex) {
                throw invalid("photos", ex.getMessage());
            }
        }
        return new Input(request.type(), orderCode, description, name, phone, email, sanitized);
    }

    /** Strips, removes control characters (newlines kept), empty -> null. */
    private static String clean(String value, int hardLimit) {
        if (value == null) return null;
        String cleaned = CONTROL.matcher(value).replaceAll("").strip();
        if (cleaned.isEmpty()) return null;
        return cleaned.length() > hardLimit ? cleaned.substring(0, hardLimit) : cleaned;
    }

    private static BadRequestException invalid(String field, String message) {
        return new BadRequestException("Request validation failed", java.util.Map.of(field, message));
    }
}
