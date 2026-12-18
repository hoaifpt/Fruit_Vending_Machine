package com.fruitmachine.backend.customerreport.service;

import com.fruitmachine.backend.customerreport.enums.ReportForm;
import com.fruitmachine.backend.customerreport.enums.ReportVerdict;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import com.fruitmachine.backend.customerreport.dto.OrderReportFormResponse;
import com.fruitmachine.backend.customerreport.dto.OrderReportRequest;
import com.fruitmachine.backend.order.entity.Order;
import java.time.temporal.ChronoUnit;
import java.util.EnumMap;
import java.util.Map;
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
    public static final String TYPE_NOT_ALLOWED = "REPORT_TYPE_NOT_ALLOWED";
    static final String CONSENT_ORDER = "Tôi đồng ý cho FreshVend lưu họ tên, số điện thoại và thông tin tài khoản ngân hàng của tôi để xử lý phản ánh và hoàn tiền. "
            + "Thông tin tài khoản ngân hàng được xóa sau 30 ngày kể từ khi phản ánh được xử lý xong.";
    static final String CONSENT_MACHINE = "Tôi đồng ý cho FreshVend lưu nội dung phản ánh và thông tin liên hệ (nếu có) để xử lý sự cố.";
    private static final Pattern ACCOUNT_NUMBER = Pattern.compile("^[0-9]{6,20}$");
    static final Pattern PHONE = Pattern.compile("^(0|\\+84)[0-9]{9,10}$");
    static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}&&[^\\n]]");
    private static final Pattern TOKEN = Pattern.compile("^[A-Za-z0-9_-]{22,32}$");
    private static final Duration DUE_AFTER = Duration.ofHours(24);
    public static final int MAX_PHOTOS = 3;
    public static final String AUDIT_FOLLOW_UP = "CUSTOMER_REPORT_FOLLOW_UP";
    /** "FVR": advisory lock class of the submissions of one order. */
    private static final int ORDER_REPORTS = 0x465652;
    /** "FVS": advisory lock class of the spoilage signal of one batch. */
    private static final int BATCH_SPOILAGE = 0x465653;
    private static final Duration SPOILAGE_WINDOW = Duration.ofHours(24);
    private static final int SPOILAGE_REPORTS = 2;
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
    private final ReportBankCipher bank;

    @Transactional(readOnly = true)
    public ReportFormResponse form(String token) {
        Machine machine = machineByToken(token);
        return new ReportFormResponse(ReportForm.MACHINE.name(), machine.getName(), machine.getCode(), ReportType.of(ReportForm.MACHINE),
                requiredFields(ReportForm.MACHINE), CONSENT_MACHINE, MAX_PHOTOS, MAX_PHOTO_BYTES);
    }

    /** Issue #113: the form of one order, with the order shown read-only. */
    @Transactional(readOnly = true)
    public OrderReportFormResponse orderForm(String orderToken) {
        Order order = orderLinks.require(orderToken);
        String product = order.getItems().stream().map(item -> item.getProduct().getName()).sorted().findFirst().orElse(null);
        return new OrderReportFormResponse(ReportForm.ORDER.name(), order.getMachine().getName(), order.getMachine().getCode(), order.getOrderCode(), product,
                order.getTotalAmount().longValueExact(), order.getCreatedAt(), OrderReportLinks.expiresAt(order), ReportType.of(ReportForm.ORDER),
                requiredFields(ReportForm.ORDER), CONSENT_ORDER, MAX_PHOTOS, MAX_PHOTO_BYTES);
    }

    /** Issue #113: order and machine come from the link; the verdict is computed from that order whatever the type. */
    @Transactional
    public ReportSubmittedResponse submitForOrder(String orderToken, OrderReportRequest request, List<MultipartFile> files, String clientIp) {
        Order order = orderLinks.require(orderToken);
        var submission = request == null ? null : new Submission(request.type(), request.description(), request.contactName(), request.contactPhone(),
                request.contactEmail(), request.bankName(), request.bankAccountNumber(), request.bankAccountHolder(), request.consent(), request.website());
        return submit(ReportForm.ORDER, order.getMachine(), order, submission, files, clientIp);
    }

    @Transactional
    public ReportSubmittedResponse submit(String token, PublicReportRequest request, List<MultipartFile> files, String clientIp) {
        Machine machine = machineByToken(token);
        var submission = request == null ? null : new Submission(request.type(), request.description(), request.contactName(), request.contactPhone(),
                request.contactEmail(), null, null, null, request.consent(), request.website());
        return submit(ReportForm.MACHINE, machine, null, submission, files, clientIp);
    }

    /** Issue #114: which fields each type of a form needs. */
    private static Map<ReportType, List<String>> requiredFields(ReportForm form) {
        Map<ReportType, List<String>> required = new EnumMap<>(ReportType.class);
        for (ReportType type : ReportType.of(form)) {
            List<String> fields = new ArrayList<>(form == ReportForm.ORDER
                    ? List.of("contactName", "contactPhone", "description", "bankName", "bankAccountNumber", "bankAccountHolder") : List.of("description"));
            if (type.aboutTheBowl()) fields.add("photos");
            fields.add("consent");
            required.put(type, fields);
        }
        return required;
    }

    /** What both forms send. */
    private record Submission(ReportType type, String description, String contactName, String contactPhone, String contactEmail, String bankName,
            String bankAccountNumber, String bankAccountHolder, Boolean consent, String website) {
        @Override
        public String toString() {
            return "Submission[" + type + "]";
        }
    }

    /** @param order the order of the link; null on the machine form */
    private ReportSubmittedResponse submit(ReportForm form, Machine machine, Order order, Submission request, List<MultipartFile> files, String clientIp) {
        if (request == null) throw new BadRequestException("The report part is required");
        // Honeypot: bots fill every field. Pretend success, store nothing.
        if (request.website() != null && !request.website().isBlank()) {
            log.info("Customer report honeypot triggered for machine {}", machine.getCode());
            return new ReportSubmittedResponse(support.randomCode(), ACCEPTED_MESSAGE);
        }
        Input input = validate(form, request, files);

        ReportOrderVerifier.Result check = order == null ? new ReportOrderVerifier.Result(ReportVerdict.NOT_APPLICABLE, null, null)
                : verifier.known(input.type(), order.getId(), order.getStatus());
        Optional<CustomerReport> open = check.orderId() == null ? Optional.empty() : openReport(check.orderId());
        var report = new CustomerReport();
        report.setCode(support.newCode());
        report.setMachineId(machine.getId());
        report.setType(input.type());
        report.setDescription(input.description());
        report.setForm(form);
        report.setOrderCodeInput(order == null ? null : order.getOrderCode());
        report.setOrderId(check.orderId());
        if (check.bowl() != null) {
            report.setBatchId(check.bowl().batchId());
            report.setSlotId(check.bowl().slotId());
        }
        report.setVerdict(check.verdict());
        report.setContactName(input.contactName());
        report.setContactPhone(input.contactPhone());
        report.setContactEmail(input.contactEmail());
        if (input.bankName() != null) {
            report.setBankName(input.bankName());
            report.setBankAccountNumberEnc(bank.encrypt(input.bankAccountNumber()));
            report.setBankAccountLast4(input.bankAccountNumber().substring(input.bankAccountNumber().length() - 4));
            report.setBankAccountHolderEnc(bank.encrypt(input.bankAccountHolder()));
        }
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
            warnAboutBatch(report, check.bowl());
            log.info("Customer report {} ({}, {}) added to the open report {} of the same order", report.getCode(), report.getType(), report.getVerdict(),
                    open.get().getCode());
            return new ReportSubmittedResponse(report.getCode(), ACCEPTED_MESSAGE);
        }
        attachWorkOrder(report, machine, check.bowl());
        reports.flush();
        log.info("Customer report {} ({}, {}) stored for machine {} with work order {}", report.getCode(), report.getType(), report.getVerdict(),
                machine.getCode(), report.getWorkOrderId());
        announce(report, machine.getCode(), check.bowl());
        warnAboutBatch(report, check.bowl());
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
                    .ifPresent(w -> join(report, w, "Phản ánh thêm " + report.getCode() + " cho cùng đơn"));
        // What the order is owed may have changed since the first submission; a candidate is told once per order.
        events.publishEvent(new RefundCandidateCheckEvent(report.getOrderId()));
    }

    /**
     * Issue #114, decision B: two spoiled-fruit reports about one batch from different orders within 24 hours are told to the Admins, once per
     * batch and 24 hours. The batch is never blocked here: POST /customer-reports/{id}/check-batch does that.
     */
    private void warnAboutBatch(CustomerReport report, ReportOrderVerifier.SoldBowl bowl) {
        if (report.getType() != ReportType.SPOILED_FRUIT || bowl == null) return;
        // Two submissions at the same time would each see only themselves.
        jdbc.query("SELECT pg_advisory_xact_lock(?, hashtext(?))", (rs, row) -> Boolean.TRUE, BATCH_SPOILAGE, bowl.batchId().toString());
        Timestamp since = Timestamp.from(clock.instant().minus(SPOILAGE_WINDOW));
        Long orders = jdbc.queryForObject("SELECT count(DISTINCT r.order_id) FROM customer_reports r JOIN product_batches b ON b.id = r.batch_id"
                + " WHERE r.batch_id = ? AND r.type = 'SPOILED_FRUIT' AND r.status <> 'REJECTED' AND r.created_at > ? AND NOT b.sale_blocked", Long.class, bowl.batchId(), since);
        if (orders == null || orders < SPOILAGE_REPORTS) return;
        String key = NotificationType.BATCH_SPOILAGE_SUSPECTED.name() + ":" + bowl.batchId() + ":";
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM notifications WHERE dedupe_key LIKE ? AND created_at > ?)", Boolean.class, key + "%", since)))
            return;
        // In this transaction, so the next submission sees it as soon as the lock is free.
        notifications.write(NotificationRequest.of(NotificationType.BATCH_SPOILAGE_SUSPECTED, "Lô " + bowl.batchCode() + " có thể bị hư",
                        orders + " khách báo trái cây hư trong 24 giờ. Kiểm tra lô và tạm ngừng bán lô nếu cần.")
                .toHoldersOf(Permissions.CUSTOMER_REPORT_MANAGE).severity(AlertSeverity.WARNING)
                .target(NotificationTargetType.CUSTOMER_REPORT, report.getId()).dedupe(key + report.getId()));
    }

    /**
     * Reports of the machine form while an unfinished customer-report INCIDENT work order exists for the machine -> that one. Otherwise a new INCIDENT work
     * order, announced by the work order notifier to every WORK_ORDER_MANAGE holder.
     */
    private void attachWorkOrder(CustomerReport report, Machine machine, ReportOrderVerifier.SoldBowl bowl) {
        if (report.getForm() == ReportForm.ORDER && report.getOrderId() != null) {
            attachOrderReport(report, machine, bowl);
            return;
        }
        if (report.getForm() == ReportForm.MACHINE) {
            List<UUID> open = entityManager.createQuery("select w.id from WorkOrder w where w.machineId = :machine and w.type = :type"
                    + " and w.source = :source and w.status in (:unfinished) order by w.createdAt, w.id", UUID.class)
                    .setParameter("machine", machine.getId()).setParameter("type", WorkOrderType.INCIDENT).setParameter("source", WorkOrderSource.CUSTOMER_REPORT)
                    .setParameter("unfinished", WorkOrderStatus.UNFINISHED).setMaxResults(1).getResultList();
            Optional<WorkOrder> existing = open.stream().findFirst().flatMap(workOrders::findForUpdateById)
                    .filter(w -> WorkOrderStatus.UNFINISHED.contains(w.getStatus()));
            if (existing.isPresent()) {
                join(report, existing.get(), "Phản ánh mới " + report.getCode());
                return;
            }
        }
        WorkOrder created = workOrderService.createBySystem(WorkOrderType.INCIDENT, WorkOrderSource.CUSTOMER_REPORT, machine.getId(),
                "[" + report.getCode() + "] " + report.getType().label(), summary(report, slotCode(report)), priority(report.getType()),
                clock.instant().plus(DUE_AFTER), List.of(), false);
        report.setWorkOrderId(created.getId());
    }

    /**
     * Issue #158: one INCIDENT work order per problem, carrying the column task Staff needs. The task: REMOVE_JAMMED for a paid order whose
     * bowl is DISPENSE_FAILED, REMOVE_DAMAGED for spoiled fruit, none otherwise (the Admin adds one). The report joins the unfinished incident
     * work order of the machine that already handles the slot or the order's dispense failure (no new work order, no "new work" notice);
     * otherwise a new one is created with the task.
     */
    private void attachOrderReport(CustomerReport report, Machine machine, ReportOrderVerifier.SoldBowl bowl) {
        UUID slotId = bowl == null ? null : bowl.slotId();
        com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType task = slotId == null ? null : switch (report.getType()) {
            case PAID_NOT_RECEIVED -> jammed(report.getOrderId(), slotId) ? com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType.REMOVE_JAMMED : null;
            case SPOILED_FRUIT -> com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType.REMOVE_DAMAGED;
            default -> null;
        };
        Optional<WorkOrder> existing = workOrderService.openIncidentFor(machine.getId(), slotId, report.getOrderId());
        if (existing.isPresent()) {
            String orderCode = jdbc.queryForObject("SELECT order_code FROM orders WHERE id = ?", String.class, report.getOrderId());
            join(report, existing.get(), "Phản ánh " + report.getCode() + " của đơn " + orderCode);
            if (task != null) workOrderService.addSystemTask(existing.get(), slotId, task);
            return;
        }
        WorkOrder created = workOrderService.createBySystem(WorkOrderType.INCIDENT, WorkOrderSource.CUSTOMER_REPORT, machine.getId(),
                "[" + report.getCode() + "] " + report.getType().label(), summary(report, slotCode(report)), priority(report.getType()),
                clock.instant().plus(DUE_AFTER), List.of(), false);
        if (task != null) workOrderService.addSystemTask(created, slotId, task);
        report.setWorkOrderId(created.getId());
    }

    /** Issue #158: the order's bowl in the slot is DISPENSE_FAILED (still in the machine). */
    private boolean jammed(UUID orderId, UUID slotId) {
        Boolean found = jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM order_item_allocations a JOIN order_items oi ON oi.id = a.order_item_id
                                 JOIN inventory_items i ON i.id = a.inventory_item_id
                                WHERE oi.order_id = ? AND i.slot_id = ? AND i.status = 'DISPENSE_FAILED')""", Boolean.class, orderId, slotId);
        return Boolean.TRUE.equals(found);
    }

    /**
     * Issue #106: every new report is told to the CUSTOMER_REPORT_MANAGE holders, also when it joined an existing work order, and may make
     * its order's payment a refund candidate. No contact data and no customer text in the notification.
     */
    /**
     * Issue #162: the one notification of a report (no separate "new work order" nor refund candidate for its payment): what the customer said,
     * where, the order and what it may be owed, and the work order handling it.
     */
    private void announce(CustomerReport report, String machineCode, ReportOrderVerifier.SoldBowl bowl) {
        String label = report.getType().label();
        String title = "Khách báo " + Character.toLowerCase(label.charAt(0)) + label.substring(1)
                + com.fruitmachine.backend.notification.text.NotificationTexts.where(machineCode, bowl == null ? null : bowl.slotCode());
        var message = new StringBuilder("Phản ánh ").append(report.getCode());
        if (report.getOrderId() != null) {
            var order = jdbc.queryForMap("SELECT order_code, total_amount FROM orders WHERE id = ?", report.getOrderId());
            message.append(", đơn ").append(order.get("order_code"));
            if (report.getVerdict() == com.fruitmachine.backend.customerreport.enums.ReportVerdict.REFUND_ELIGIBLE
                    || report.getVerdict() == com.fruitmachine.backend.customerreport.enums.ReportVerdict.DELIVERED_PER_MACHINE)
                message.append(", có thể hoàn ").append(com.fruitmachine.backend.notification.text.NotificationTexts.money((java.math.BigDecimal) order.get("total_amount")));
        }
        message.append('.');
        if (report.getType() == ReportType.WRONG_ITEM && bowl != null) message.append(" Kiểm tra ngăn ").append(bowl.slotCode()).append(" có nạp nhầm sản phẩm.");
        if (report.getWorkOrderId() != null) workOrders.findDetailsById(report.getWorkOrderId()).ifPresent(w -> message.append(com.fruitmachine.backend.notification.text.NotificationTexts.workOrderSentence(
                w.getType(), w.getCode(), w.getAssignee() == null ? null : w.getAssignee().getFullName())));
        notifications.publish(NotificationRequest.of(NotificationType.CUSTOMER_REPORT, title, message.toString())
                .toHoldersOf(Permissions.CUSTOMER_REPORT_MANAGE)
                .severity(report.getForm() == ReportForm.ORDER ? AlertSeverity.WARNING : AlertSeverity.INFO)
                .target(NotificationTargetType.CUSTOMER_REPORT, report.getId()).workOrder(report.getWorkOrderId())
                .dedupe("CUSTOMER_REPORT:" + report.getId()));
        if (report.getOrderId() != null) events.publishEvent(new RefundCandidateCheckEvent(report.getOrderId()));
    }

    private void join(CustomerReport report, WorkOrder workOrder, String note) {
        report.setWorkOrderId(workOrder.getId());
        workOrderService.recordSystemNote(workOrder, note, JsonNodeFactory.instance.objectNode().put("customerReportId", report.getId().toString())
                .put("reportCode", report.getCode()).put("type", report.getType().name()).put("verdict", report.getVerdict().name()));
    }

    /**
     * What happened, never who reported it (no contact data). Issue #162: Vietnamese, no codes, e.g. "Khách báo trái cây hư (RPT-…), đơn ORD-…,
     * ngăn A. Kiểm tra và bỏ hộp hỏng."; the customer's own words follow.
     */
    private static String summary(CustomerReport report, String slotCode) {
        String label = report.getType().label();
        var text = new StringBuilder("Khách báo ").append(Character.toLowerCase(label.charAt(0))).append(label.substring(1)).append(" (").append(report.getCode()).append(")");
        if (report.getOrderCodeInput() != null) text.append(", đơn ").append(report.getOrderCodeInput());
        if (slotCode != null) text.append(", ngăn ").append(slotCode);
        text.append(". ").append(switch (report.getType()) {
            case PAID_NOT_RECEIVED -> "Kiểm tra ngăn và lấy hộp bị kẹt nếu có.";
            case WRONG_ITEM -> "Kiểm tra ngăn có nạp nhầm sản phẩm không.";
            case SPOILED_FRUIT -> "Kiểm tra và bỏ hộp hỏng.";
            default -> "Kiểm tra máy.";
        });
        if (report.getOrderCodeInput() != null) text.append("\nKiểm tra đơn: ")
                .append(com.fruitmachine.backend.notification.text.NotificationTexts.verdict(report.getVerdict())).append('.');
        if (report.getDescription() != null) text.append("\nKhách ghi: ").append(report.getDescription());
        return text.length() > 2000 ? text.substring(0, 2000) : text.toString();
    }

    private String slotCode(CustomerReport report) {
        if (report.getSlotId() == null) return null;
        return jdbc.queryForObject("SELECT slot_code FROM machine_slots WHERE id = ?", String.class, report.getSlotId());
    }

    private static WorkOrderPriority priority(ReportType type) {
        return switch (type) {
            case PAID_NOT_RECEIVED, MACHINE_FAULT, SCREEN_FAULT -> WorkOrderPriority.HIGH;
            case WRONG_ITEM, SPOILED_FRUIT -> WorkOrderPriority.NORMAL;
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

    private record Input(ReportType type, String description, String contactName, String contactPhone, String contactEmail, String bankName, String bankAccountNumber,
            String bankAccountHolder, List<ImageProcessor.ProcessedImage> photos) {
        @Override
        public String toString() {
            return "Input[" + type + "]";
        }
    }

    /** Issue #114: every problem at once, one entry per field, so the page can mark them all. Photos are decoded only when the rest is right. */
    private Input validate(ReportForm form, Submission request, List<MultipartFile> files) {
        ReportType type = request.type();
        if (type == null) throw invalid("type", "type is required");
        if (type.form() != form)
            throw new BadRequestException(TYPE_NOT_ALLOWED + ": " + type + " does not belong to this form", Map.of("type", "one of " + ReportType.of(form)));
        boolean order = form == ReportForm.ORDER;
        Map<String, String> errors = new LinkedHashMap<>();
        String name = text(errors, "contactName", request.contactName(), 100, order);
        String phone = text(errors, "contactPhone", request.contactPhone(), 20, order);
        if (phone != null && !PHONE.matcher(phone).matches()) errors.put("contactPhone", "contactPhone must be a Vietnamese phone number");
        String email = text(errors, "contactEmail", request.contactEmail(), 254, false);
        if (email != null && !EMAIL.matcher(email).matches()) errors.put("contactEmail", "contactEmail is not a valid e-mail address");
        String description = text(errors, "description", request.description(), 1000, true);
        String bankName = text(errors, "bankName", request.bankName(), 100, order);
        String number = text(errors, "bankAccountNumber", request.bankAccountNumber() == null ? null : request.bankAccountNumber().replaceAll("\\s", ""), 20, order);
        if (number != null && !ACCOUNT_NUMBER.matcher(number).matches()) errors.put("bankAccountNumber", "bankAccountNumber must be 6 to 20 digits");
        String holder = text(errors, "bankAccountHolder", request.bankAccountHolder() == null ? null
                : request.bankAccountHolder().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT), 100, order);
        if (!Boolean.TRUE.equals(request.consent())) errors.put("consent", "consent must be true");
        List<MultipartFile> uploads = files == null ? List.of() : files.stream().filter(f -> f != null && !f.isEmpty()).toList();
        if (uploads.size() > MAX_PHOTOS) errors.put("photos", "at most 3 photos");
        if (uploads.isEmpty() && type.aboutTheBowl()) errors.put("photos", "at least one photo is required for " + type);
        if (!errors.isEmpty()) throw new BadRequestException("Request validation failed", errors);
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
        return new Input(type, description, name, phone, email, bankName, number, holder, sanitized);
    }

    private static String text(Map<String, String> errors, String field, String value, int max, boolean required) {
        String cleaned = clean(value);
        if (cleaned == null && required) errors.put(field, field + " is required");
        if (cleaned != null && cleaned.length() > max) errors.put(field, field + " must be at most " + max + " characters");
        return cleaned;
    }

    /** Strips, removes control characters (newlines kept), empty -> null. */
    private static String clean(String value) {
        if (value == null) return null;
        String cleaned = CONTROL.matcher(value).replaceAll("").strip();
        return cleaned.isEmpty() ? null : cleaned;
    }

    private static BadRequestException invalid(String field, String message) {
        return new BadRequestException("Request validation failed", Map.of(field, message));
    }
}
