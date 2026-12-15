package com.fruitmachine.backend.notification;

import com.fasterxml.jackson.databind.JsonNode;
import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.alert.enums.AlertType;
import com.fruitmachine.backend.alert.service.AlertService;
import com.fruitmachine.backend.alert.service.AlertSpec;
import com.fruitmachine.backend.alert.service.MachineHealthCheckService;
import com.fruitmachine.backend.dispense.service.DispenseService;
import com.fruitmachine.backend.dispense.service.MachineCommandGateway;
import com.fruitmachine.backend.mqtt.MachineMessageHandler;
import com.fruitmachine.backend.notification.enums.NotificationTargetType;
import com.fruitmachine.backend.notification.enums.NotificationType;
import com.fruitmachine.backend.notification.service.NotificationPublisher;
import com.fruitmachine.backend.notification.service.NotificationRequest;
import com.fruitmachine.backend.payment.refund.event.RefundCandidateCheckEvent;
import com.fruitmachine.backend.support.AbstractWebhookIntegrationTest;
import com.fruitmachine.backend.support.TestDataFactory;
import com.fruitmachine.backend.support.WorkOrderFixtures;
import com.fruitmachine.backend.workorder.enums.WorkOrderPriority;
import com.fruitmachine.backend.workorder.enums.WorkOrderSource;
import com.fruitmachine.backend.workorder.enums.WorkOrderType;
import com.fruitmachine.backend.workorder.job.WorkOrderOverdueJob;
import com.fruitmachine.backend.workorder.service.WorkOrderService;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** Issue #106: who gets each notification type, its target and the page it opens per role, sent once, never undoing its source. */
@Import(NotificationTargetsIntegrationTest.TransportConfig.class)
class NotificationTargetsIntegrationTest extends AbstractWebhookIntegrationTest {
    static final String WORK_ORDERS = "/api/v1/work-orders";
    /** Well formed, matches no order. */

    @Autowired DispenseService dispense;
    @Autowired com.fruitmachine.backend.security.jwt.JwtService jwt;
    @Autowired com.fruitmachine.backend.security.user.CustomUserDetailsService userDetails;
    @Autowired AlertService alertService;
    @Autowired MachineHealthCheckService healthChecks;
    @Autowired MachineMessageHandler messages;
    @Autowired WorkOrderService workOrderService;
    @Autowired WorkOrderOverdueJob overdueJob;
    @Autowired TransactionTemplate transactions;
    @Autowired ApplicationEventPublisher events;
    @Autowired com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter limiter;
    @MockitoSpyBean NotificationPublisher publisher;

    /** A second ADMIN, so a notification about the first one's action has a manager to reach. */
    TestDataFactory.Account boss;

    @TestConfiguration(proxyBeanMethods = false)
    static class TransportConfig {
        @Bean
        @Primary
        MachineCommandGateway connectedGateway() {
            return new MachineCommandGateway() {
                @Override
                public boolean sendDispense(String machineCode, String commandCode, String columnCode) { return true; }

                @Override
                public boolean sendMaintenance(String machineCode, String commandType, String commandCode, String columnCode) { return true; }

                @Override
                public boolean sendReset(String machineCode, String commandCode) { return true; }
            };
        }
    }

    @BeforeEach
    void secondAdmin() throws Exception {
        limiter.reset();
        boss = fixtures.staff(admin.token(), PASSWORD);
        jdbc.update("UPDATE user_roles SET role_id = (SELECT id FROM roles WHERE name = 'ADMIN') WHERE user_id = ?", boss.id());
        jdbc.update("DELETE FROM notifications");
    }

    List<JsonNode> mine(TestDataFactory.Account account, NotificationType type) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        // Issue #141: access tokens last 15 minutes and these tests move the clock further: read with a token issued now.
        String token = jwt.generateToken(userDetails.loadUserById(account.id()));
        fixtures.api("GET", "/api/v1/notifications/me?size=100&type=" + type, null, token, 200).path("content").forEach(out::add);
        return out;
    }

    JsonNode only(TestDataFactory.Account account, NotificationType type) throws Exception {
        var list = mine(account, type);
        assertThat(list).as("%s notifications", type).hasSize(1);
        return list.getFirst();
    }

    void assertNotification(JsonNode n, NotificationTargetType target, Object id, String path) {
        assertThat(n.path("targetType").asText()).isEqualTo(target.name());
        assertThat(n.path("targetId").asText()).isEqualTo(id.toString());
        assertThat(n.path("actionPath").asText()).isEqualTo(path);
    }

    UUID id(JsonNode node) {
        return UUID.fromString(node.path("id").asText());
    }

    String machineCode(UUID machine) {
        return jdbc.queryForObject("SELECT code FROM machines WHERE id = ?", String.class, machine);
    }

    JsonNode workOrder(UUID machine, UUID assignee, Object... more) throws Exception {
        var body = new HashMap<String, Object>(Map.of("type", "MAINTENANCE", "machineId", machine, "title", "Bảo trì"));
        if (assignee != null) body.put("assigneeId", assignee);
        for (int i = 0; i < more.length; i += 2) body.put((String) more[i], more[i + 1]);
        return fixtures.api("POST", WORK_ORDERS, body, admin.token(), 201);
    }

    JsonNode act(JsonNode order, String action, Map<String, Object> more, TestDataFactory.Account as) throws Exception {
        var body = new HashMap<>(more);
        body.put("version", jdbc.queryForObject("SELECT version FROM work_orders WHERE id = ?", Long.class, id(order)));
        return fixtures.api("POST", WORK_ORDERS + "/" + id(order) + "/" + action, body.isEmpty() ? null : body, as.token(), 200);
    }

    // ---- orders ----

    PlacedOrder paidOrder() throws Exception {
        PlacedOrder order = placeOrder();
        pay(order, 201);
        assertThat(paid(referenceOf(order.orderId()), "TXN-" + order.orderId(), orderTotal(order.orderId()))).isEqualTo(200);
        return order;
    }

    void machineReports(PlacedOrder order, String event) {
        dispense.handleMachineEvent(machineCode(order.shop().machineId()), event,
                jdbc.queryForObject("SELECT command_code FROM dispense_commands WHERE order_id = ?", String.class, order.orderId()));
    }

    PlacedOrder failedOrder() throws Exception {
        PlacedOrder order = paidOrder();
        machineReports(order, DispenseService.EVENT_ABORTED);
        assertThat(orderStatus(order.orderId())).isEqualTo("DISPENSE_FAILED");
        return order;
    }

    PlacedOrder completedOrder() throws Exception {
        PlacedOrder order = paidOrder();
        machineReports(order, DispenseService.EVENT_ACCEPTED);
        machineReports(order, DispenseService.EVENT_COMPLETED);
        assertThat(orderStatus(order.orderId())).isEqualTo("COMPLETED");
        return order;
    }

    UUID payTwice(PlacedOrder order) throws Exception {
        String second = insertPendingAttempt(order.orderId(), "TEST-DUP-" + order.orderId().toString().substring(0, 8), orderTotal(order.orderId()));
        assertThat(paid(second, "TXN-DUP-" + order.orderId(), orderTotal(order.orderId()))).isEqualTo(200);
        return paymentId(second);
    }

    /** Through the link of the order (issue #113), with everything the form needs (issue #114). */
    String submitReport(PlacedOrder order, String description) throws Exception {
        String token = jdbc.queryForObject("SELECT report_token FROM orders WHERE id = ?", String.class, order.orderId());
        var body = Map.of("type", "PAID_NOT_RECEIVED", "description", description, "contactName", "An Nguyen", "contactPhone", "0901234567",
                "contactEmail", "an.nguyen@example.com", "bankName", "Vietcombank", "bankAccountNumber", "0123456789", "bankAccountHolder", "Nguyen Van An", "consent", true);
        var response = mvc.perform(multipart("/api/v1/public/order-reports/" + token + "/reports")
                .file(new MockMultipartFile("report", "", "application/json", json.writeValueAsBytes(body)))).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
        return json.readTree(response.getContentAsString()).path("data").path("reportCode").asText();
    }

    // ---- money and customers ----

    @Test
    void everyKindOfRefundCandidateIsToldOnceToThePaymentRefundHolders() throws Exception {
        PlacedOrder failed = failedOrder();
        UUID payment = paymentId(referenceOf(failed.orderId()));
        var n = only(admin, NotificationType.REFUND_CANDIDATE);
        assertNotification(n, NotificationTargetType.PAYMENT, payment, "/admin/refunds?paymentId=" + payment);
        assertThat(n.path("title").asText()).matches("Cần hoàn \\d{1,3}(\\.\\d{3})* ₫ cho " + failed.orderCode());
        assertThat(mine(boss, NotificationType.REFUND_CANDIDATE)).hasSize(1);
        assertThat(mine(staff, NotificationType.REFUND_CANDIDATE)).isEmpty();
        // The same order checked again (redelivery, another event): nothing new.
        for (int i = 0; i < 2; i++) transactions.executeWithoutResult(s -> events.publishEvent(new RefundCandidateCheckEvent(failed.orderId())));
        assertThat(mine(admin, NotificationType.REFUND_CANDIDATE)).hasSize(1);

        // LATE_PAYMENT: money for a cancelled order.
        jdbc.update("DELETE FROM notifications");
        PlacedOrder late = placeOrder();
        pay(late, 201);
        kioskJson("POST", late.order() + "/cancel", late.shop().key(), null, 200);
        paid(referenceOf(late.orderId()), "TXN-LATE-" + late.orderId(), orderTotal(late.orderId()));
        assertThat(only(admin, NotificationType.REFUND_CANDIDATE).path("targetId").asText()).isEqualTo(paymentId(referenceOf(late.orderId())).toString());

        // DUPLICATE_PAYMENT: after the order completed, and while it is being served (a candidate only once it completed).
        jdbc.update("DELETE FROM notifications");
        PlacedOrder completed = completedOrder();
        assertThat(mine(admin, NotificationType.REFUND_CANDIDATE)).as("a normal sale").isEmpty();
        UUID duplicate = payTwice(completed);
        assertThat(only(admin, NotificationType.REFUND_CANDIDATE).path("targetId").asText()).isEqualTo(duplicate.toString());
        jdbc.update("DELETE FROM notifications");
        PlacedOrder serving = paidOrder();
        UUID early = payTwice(serving);
        assertThat(mine(admin, NotificationType.REFUND_CANDIDATE)).isEmpty();
        machineReports(serving, DispenseService.EVENT_ACCEPTED);
        machineReports(serving, DispenseService.EVENT_COMPLETED);
        assertThat(only(admin, NotificationType.REFUND_CANDIDATE).path("targetId").asText()).isEqualTo(early.toString());

        // CUSTOMER_REPORT: the customer of a completed order says nothing came out.
        jdbc.update("DELETE FROM notifications");
        PlacedOrder reported = completedOrder();
        submitReport(reported, "Không nhận được hàng");
        assertThat(only(admin, NotificationType.REFUND_CANDIDATE).path("targetId").asText()).isEqualTo(paymentId(referenceOf(reported.orderId())).toString());
    }

    @Test
    void aCustomerReportIsToldOncePerOrderAndCarriesNoContactData() throws Exception {
        PlacedOrder order = failedOrder();
        jdbc.update("DELETE FROM notifications");
        String first = submitReport(order, "Gọi tôi số 0901234567");
        UUID report = jdbc.queryForObject("SELECT id FROM customer_reports WHERE code = ?", UUID.class, first);
        var n = only(admin, NotificationType.CUSTOMER_REPORT);
        assertNotification(n, NotificationTargetType.CUSTOMER_REPORT, report, "/admin/customer-reports/" + report);
        assertThat(n.path("title").asText()).isEqualTo("Khách báo không nhận hàng " + order.orderCode());
        assertThat(mine(staff, NotificationType.CUSTOMER_REPORT)).isEmpty();
        String second = submitReport(order, "Vẫn chưa nhận được");
        assertThat(count("SELECT count(DISTINCT work_order_id) FROM customer_reports WHERE code IN (?, ?)", first, second)).isEqualTo(1);
        // Issue #113: added to the open report of the order, which the managers know already.
        assertThat(mine(admin, NotificationType.CUSTOMER_REPORT)).hasSize(1);
        assertThat(jdbc.queryForList("SELECT title, message FROM notifications WHERE type = 'CUSTOMER_REPORT'").toString())
                .doesNotContain("0901234567", "An Nguyen", "Vietcombank", "0123456789");
    }

    @Test
    void aSuccessAfterTheRefundIsToldToThePaymentRefundHolders() throws Exception {
        PlacedOrder order = failedOrder();
        fixtures.api("POST", "/api/v1/payments/" + paymentId(referenceOf(order.orderId())) + "/refund",
                Map.of("reason", "DISPENSE_FAILED", "transferReference", "FT-NOTE-1"), admin.token(), 200);
        machineReports(order, DispenseService.EVENT_COMPLETED);
        machineReports(order, DispenseService.EVENT_COMPLETED);
        assertNotification(only(admin, NotificationType.LATE_SUCCESS_AFTER_REFUND), NotificationTargetType.ORDER, order.orderId(), "/admin/orders/" + order.orderId());
        assertThat(mine(staff, NotificationType.LATE_SUCCESS_AFTER_REFUND)).isEmpty();
    }

    // ---- alerts ----

    UUID raise(UUID machine, UUID slot, AlertType type, AlertSeverity severity) {
        String key = type + ":" + UUID.randomUUID();
        transactions.executeWithoutResult(s -> alertService.raise(new AlertSpec(type, severity, machine, slot, null, key, "Tiêu đề " + type, "Chi tiết"),
                clock.instant().truncatedTo(ChronoUnit.MICROS)));
        return jdbc.queryForObject("SELECT id FROM alerts WHERE dedupe_key = ?", UUID.class, key);
    }

    @Test
    void alertsOpenTheRestockFormOrTheAlertAndCriticalOnesReachTheWorkerOnThatMachine() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        UUID slot = createSlot(machine, "A", 5);
        UUID low = raise(machine, slot, AlertType.LOW_STOCK, AlertSeverity.WARNING);
        var n = only(admin, NotificationType.ALERT);
        assertNotification(n, NotificationTargetType.ALERT, low, "/admin/tickets/new?machineId=" + machine + "&from=low-stock&alertId=" + low);
        assertThat(n.path("title").asText()).isEqualTo("Ngăn A máy " + machineCode(machine) + " sắp hết hàng");

        var elsewhere = fixtures.staff(admin.token(), PASSWORD);
        WorkOrderFixtures.inProgress(jdbc, fixtures.machine(admin.token()), elsewhere.id());
        UUID workOrder = WorkOrderFixtures.inProgress(jdbc, machine, staff.id());
        raise(machine, null, AlertType.LOW_TEMPERATURE, AlertSeverity.WARNING);
        assertThat(mine(staff, NotificationType.ALERT)).as("not CRITICAL").isEmpty();
        jdbc.update("DELETE FROM notifications");
        UUID critical = raise(machine, null, AlertType.HIGH_TEMPERATURE, AlertSeverity.CRITICAL);
        assertNotification(only(admin, NotificationType.ALERT), NotificationTargetType.ALERT, critical, "/admin/alerts/" + critical);
        var worker = only(staff, NotificationType.ALERT);
        assertNotification(worker, NotificationTargetType.ALERT, critical, "/admin/my-work/" + workOrder);
        assertThat(worker.path("title").asText()).isEqualTo("Tiêu đề HIGH_TEMPERATURE");
        assertThat(mine(elsewhere, NotificationType.ALERT)).as("working on another machine").isEmpty();

        // An Admin doing the work gets one notification, as a manager.
        jdbc.update("DELETE FROM notifications");
        jdbc.update("UPDATE work_orders SET assignee_id = ? WHERE id = ?", admin.id(), workOrder);
        UUID again = raise(machine, null, AlertType.HIGH_TEMPERATURE, AlertSeverity.CRITICAL);
        assertThat(only(admin, NotificationType.ALERT).path("actionPath").asText()).isEqualTo("/admin/alerts/" + again);
    }

    // ---- work orders ----

    @Test
    void theAssigneeFollowsTheWorkOrderAndThePreviousOneIsTold() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        var order = workOrder(machine, staff.id());
        UUID id = id(order);
        String staffPath = "/admin/my-work/" + id, adminPath = "/admin/tickets/" + id;
        var assigned = only(staff, NotificationType.WORK_ORDER_ASSIGNED);
        assertNotification(assigned, NotificationTargetType.WORK_ORDER, id, staffPath);
        assertThat(assigned.path("title").asText()).isEqualTo("Bạn được giao " + order.path("code").asText());
        assertThat(assigned.path("workOrderId").asText()).isEqualTo(id.toString());

        fixtures.api("PATCH", WORK_ORDERS + "/" + id, Map.of("title", "Bảo trì quạt", "version", order.path("version").asLong()), admin.token(), 200);
        assertNotification(only(staff, NotificationType.WORK_ORDER_UPDATED), NotificationTargetType.WORK_ORDER, id, staffPath);

        // Reassigned to an Admin: the previous assignee is told, the new one opens the Admin page.
        act(order, "assign", Map.of("assigneeId", boss.id()), admin);
        assertNotification(only(staff, NotificationType.WORK_ORDER_UNASSIGNED), NotificationTargetType.WORK_ORDER, id, "/admin/my-work");
        assertNotification(only(boss, NotificationType.WORK_ORDER_ASSIGNED), NotificationTargetType.WORK_ORDER, id, adminPath);
        act(order, "unassign", Map.of(), admin);
        assertNotification(only(boss, NotificationType.WORK_ORDER_UNASSIGNED), NotificationTargetType.WORK_ORDER, id, adminPath);

        act(order, "assign", Map.of("assigneeId", staff.id()), admin);
        act(order, "cancel", Map.of("reason", "Không cần"), admin);
        var cancelled = only(staff, NotificationType.WORK_ORDER_CANCELLED);
        assertNotification(cancelled, NotificationTargetType.WORK_ORDER, id, staffPath);
        assertThat(cancelled.path("title").asText()).isEqualTo(order.path("code").asText() + " đã bị hủy");
        // The Admin who did all of it was never told, nor when they unassign themself.
        act(workOrder(machine, admin.id()), "unassign", Map.of(), admin);
        assertThat(count("SELECT count(*) FROM notifications WHERE user_id = ?", admin.id())).isZero();
    }

    @Test
    void acceptDeclineDoneSystemAndTaskNoticesHaveTheirTypeTargetAndPath() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        UUID slot = createSlot(machine, "A", 5);
        var order = workOrder(machine, staff.id());
        UUID id = id(order);
        String staffPath = "/admin/my-work/" + id, adminPath = "/admin/tickets/" + id;
        fixtures.accept(id, staff.token());
        var accepted = only(admin, NotificationType.WORK_ORDER_ACCEPTED);
        assertNotification(accepted, NotificationTargetType.WORK_ORDER, id, adminPath);
        assertThat(accepted.path("title").asText()).isEqualTo("Core test staff đã nhận " + order.path("code").asText());
        assertThat(mine(boss, NotificationType.WORK_ORDER_ACCEPTED)).as("the creator only").isEmpty();
        fixtures.checkIn(id, staff.token(), 200);
        fixtures.api("POST", WORK_ORDERS + "/" + id + "/tasks", Map.of("slotId", slot, "type", "REFILL"), admin.token(), 201);
        assertNotification(only(staff, NotificationType.WORK_ORDER_TASK_ADDED), NotificationTargetType.WORK_ORDER, id, staffPath);
        jdbc.update("UPDATE work_order_tasks SET status = 'DONE', done_at = now() WHERE work_order_id = ?", id);
        fixtures.finishWork(id, "Xong", staff.token());
        assertNotification(only(admin, NotificationType.WORK_ORDER_DONE), NotificationTargetType.WORK_ORDER, id, adminPath);
        assertNotification(only(boss, NotificationType.WORK_ORDER_DONE), NotificationTargetType.WORK_ORDER, id, adminPath);
        assertThat(mine(staff, NotificationType.WORK_ORDER_DONE)).as("their own action").isEmpty();

        // Declined: every manager, with who and why.
        var declined = workOrder(machine, staff.id());
        fixtures.api("POST", WORK_ORDERS + "/" + id(declined) + "/decline", Map.of("reason", "Xe hỏng"), staff.token(), 200);
        for (var manager : List.of(admin, boss)) {
            var n = only(manager, NotificationType.WORK_ORDER_DECLINED);
            assertNotification(n, NotificationTargetType.WORK_ORDER, id(declined), "/admin/tickets/" + id(declined));
            assertThat(n.path("title").asText()).isEqualTo("Core test staff từ chối " + declined.path("code").asText());
            assertThat(n.path("message").asText()).contains("Xe hỏng");
        }
        assertThat(mine(staff, NotificationType.WORK_ORDER_DECLINED)).isEmpty();

        var system = transactions.execute(s -> workOrderService.createBySystem(WorkOrderType.MAINTENANCE, WorkOrderSource.CUSTOMER_REPORT, machine, "Hệ thống",
                null, WorkOrderPriority.LOW, null, List.of()));
        assertNotification(only(admin, NotificationType.WORK_ORDER_SYSTEM_CREATED), NotificationTargetType.WORK_ORDER, system.getId(), "/admin/tickets/" + system.getId());
        assertThat(mine(staff, NotificationType.WORK_ORDER_SYSTEM_CREATED)).isEmpty();
    }

    @Test
    void dueSoonIsToldOncePerDueTimeAndOverdueAlsoToTheManagers() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        var order = workOrder(machine, staff.id(), "dueAt", clock.instant().plus(Duration.ofMinutes(130)).toString());
        workOrder(machine, null, "dueAt", clock.instant().plus(Duration.ofMinutes(90)).toString());
        overdueJob.announceDueSoon(clock.instant());
        assertThat(mine(staff, NotificationType.WORK_ORDER_DUE_SOON)).as("more than 2 hours left").isEmpty();
        clock.advance(Duration.ofMinutes(15));
        overdueJob.announceDueSoon(clock.instant());
        overdueJob.announceDueSoon(clock.instant());
        assertNotification(only(staff, NotificationType.WORK_ORDER_DUE_SOON), NotificationTargetType.WORK_ORDER, id(order), "/admin/my-work/" + id(order));
        assertThat(mine(admin, NotificationType.WORK_ORDER_DUE_SOON)).as("the other one has no assignee").isEmpty();
        // A new due time is announced again.
        fixtures.api("PATCH", WORK_ORDERS + "/" + id(order), Map.of("dueAt", clock.instant().plus(Duration.ofMinutes(5)).toString(),
                "version", order.path("version").asLong()), jwt.generateToken(userDetails.loadUserById(admin.id())), 200);
        overdueJob.announceDueSoon(clock.instant());
        assertThat(mine(staff, NotificationType.WORK_ORDER_DUE_SOON)).hasSize(2);

        clock.advance(Duration.ofMinutes(6));
        overdueJob.runOnce(clock.instant());
        overdueJob.runOnce(clock.instant());
        overdueJob.announceDueSoon(clock.instant());
        assertNotification(only(staff, NotificationType.WORK_ORDER_OVERDUE), NotificationTargetType.WORK_ORDER, id(order), "/admin/my-work/" + id(order));
        assertNotification(only(admin, NotificationType.WORK_ORDER_OVERDUE), NotificationTargetType.WORK_ORDER, id(order), "/admin/tickets/" + id(order));
        assertThat(mine(staff, NotificationType.WORK_ORDER_DUE_SOON)).hasSize(2);
    }

    // ---- machine and commands ----

    JsonNode command(UUID machine, String path, Map<String, Object> body, TestDataFactory.Account as) throws Exception {
        jdbc.update("UPDATE machines SET status = 'MAINTENANCE', firmware_version = '0.5.0', last_seen_at = ?, last_offline_at = NULL WHERE id = ?", Timestamp.from(clock.instant()), machine);
        var builder = request(org.springframework.http.HttpMethod.POST, "/api/v1/machines/" + machine + path).contentType("application/json")
                .header("Authorization", "Bearer " + as.token()).header("Idempotency-Key", "n-" + UUID.randomUUID().toString().substring(0, 12));
        if (body != null) builder.content(json.writeValueAsString(body));
        var response = mvc.perform(builder).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
        return json.readTree(response.getContentAsString()).path("data");
    }

    void event(UUID machine, JsonNode command, String outcome) throws Exception {
        String prefix = com.fruitmachine.backend.maintenance.enums.MaintenanceOperation.valueOf(command.path("operation").asText()).commandType() + "_";
        var envelope = Map.of("schemaVersion", 1, "messageId", "n-" + UUID.randomUUID().toString().substring(0, 12), "machineCode", machineCode(machine),
                "payload", Map.of("eventType", prefix + outcome, "details", Map.of("commandId", command.path("commandCode").asText())));
        messages.handle(machineCode(machine), "events", json.writeValueAsBytes(envelope));
    }

    @Test
    void theRequesterIsToldThatACommandNeedsAttentionAndAnOpenColumnIsTold() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        UUID slot = createSlot(machine, "A", 10);
        load(fixtures.batch(createProduct("Notice bowl", "35000"), 2, admin.token()), slot, 2);
        UUID order = WorkOrderFixtures.inProgress(jdbc, machine, staff.id());
        String column = "/slots/" + slot + "/maintenance-commands";
        var aborted = command(machine, column, Map.of("operation", "CLOSE_UPPER", "workOrderId", order), staff);
        event(machine, aborted, "ABORTED");
        event(machine, aborted, "ABORTED");
        assertNotification(only(staff, NotificationType.COMMAND_ATTENTION), NotificationTargetType.MAINTENANCE_COMMAND, id(aborted), "/admin/my-work/" + order);
        assertThat(mine(admin, NotificationType.COMMAND_ATTENTION)).as("only the requester").isEmpty();
        fixtures.api("POST", "/api/v1/maintenance-commands/" + id(aborted) + "/reconcile", Map.of("outcome", "NOT_DONE"), staff.token(), 200);

        // Requested by an Admin who took the work order over (issue #132): the Admin page.
        jdbc.update("UPDATE work_orders SET assignee_id = ? WHERE id = ?", admin.id(), order);
        var byAdmin = command(machine, column, Map.of("operation", "CLOSE_UPPER", "workOrderId", order), admin);
        event(machine, byAdmin, "ABORTED");
        assertNotification(only(admin, NotificationType.COMMAND_ATTENTION), NotificationTargetType.MAINTENANCE_COMMAND, id(byAdmin), "/admin/tickets/" + order);
        fixtures.api("POST", "/api/v1/maintenance-commands/" + id(byAdmin) + "/reconcile", Map.of("outcome", "NOT_DONE"), admin.token(), 200);
        jdbc.update("UPDATE work_orders SET assignee_id = ? WHERE id = ?", staff.id(), order);

        var empty = command(machine, column, Map.of("operation", "OPEN_ALL", "workOrderId", order), staff);
        event(machine, empty, "ACCEPTED");
        event(machine, empty, "COMPLETED");
        clock.advance(Duration.ofMinutes(16));
        healthChecks.checkMachine(machine, clock.instant());
        healthChecks.checkMachine(machine, clock.instant());
        assertNotification(only(staff, NotificationType.COLUMN_OPEN_TOO_LONG), NotificationTargetType.WORK_ORDER, order, "/admin/my-work/" + order);
        assertNotification(only(admin, NotificationType.COLUMN_OPEN_TOO_LONG), NotificationTargetType.WORK_ORDER, order, "/admin/tickets/" + order);
    }

    @Autowired com.fruitmachine.backend.maintenance.service.MaintenanceCommandService commands;

    @Test
    void aFailedResetOpensTheMachineAndASkippedPlanOpensThePlan() throws Exception {
        UUID machine = fixtures.machine(admin.token());
        var reset = command(machine, "/reset", null, admin);
        // No answer until the command is given up.
        for (int i = 0; i < 40 && mine(admin, NotificationType.COMMAND_ATTENTION).isEmpty(); i++) {
            clock.advance(Duration.ofSeconds(30));
            commands.expireOrResend(id(reset));
        }
        assertNotification(only(admin, NotificationType.COMMAND_ATTENTION), NotificationTargetType.MACHINE, machine, "/admin/machines/" + machine);

        var plan = fixtures.api("POST", "/api/v1/maintenance-plans", Map.of("machineId", machine, "title", "Vệ sinh", "intervalDays", 7, "leadDays", 0,
                "defaultAssigneeId", staff.id()), admin.token(), 201);
        transactions.executeWithoutResult(s -> events.publishEvent(new com.fruitmachine.backend.maintenanceplan.event.MaintenancePlanSkippedEvent(id(plan),
                "MACHINE_INACTIVE", java.time.LocalDate.of(2027, 1, 1), null)));
        assertNotification(only(admin, NotificationType.PLAN_SKIPPED), NotificationTargetType.MAINTENANCE_PLAN, id(plan), "/admin/maintenance-schedules/" + id(plan));
        assertThat(mine(staff, NotificationType.PLAN_SKIPPED)).isEmpty();
    }

    // ---- publisher and API ----

    @Test
    void nothingIsSentForARolledBackActionAndAFailedNotificationUndoesNothing() throws Exception {
        var request = NotificationRequest.of(NotificationType.SYSTEM, "Thử", null).to(staff.id()).dedupe("TEST:1");
        transactions.executeWithoutResult(s -> {
            publisher.publish(request);
            s.setRollbackOnly();
        });
        assertThat(mine(staff, NotificationType.SYSTEM)).isEmpty();
        transactions.executeWithoutResult(s -> publisher.publish(request));
        publisher.publish(request);
        var n = only(staff, NotificationType.SYSTEM);
        assertThat(n.path("targetType").isNull()).isTrue();
        assertThat(n.path("actionPath").isNull()).isTrue();

        PlacedOrder order = paidOrder();
        UUID machine = fixtures.machine(admin.token());
        jdbc.update("DELETE FROM notifications");
        // The spy behind the transaction proxy.
        NotificationPublisher target = AopTestUtils.getUltimateTargetObject(publisher);
        doThrow(new IllegalStateException("Test-only notification failure")).when(target).write(any());
        try {
            machineReports(order, DispenseService.EVENT_ABORTED);
            assertThat(orderStatus(order.orderId())).isEqualTo("DISPENSE_FAILED");
            String report = submitReport(order, "Không nhận được hàng");
            assertThat(count("SELECT count(*) FROM customer_reports WHERE code = ? AND work_order_id IS NOT NULL", report)).isEqualTo(1);
            assertThat(workOrder(machine, staff.id()).path("status").asText()).isEqualTo("ASSIGNED");
            raise(machine, null, AlertType.HIGH_TEMPERATURE, AlertSeverity.CRITICAL);
        } finally {
            reset(target);
        }
        assertThat(count("SELECT count(*) FROM notifications")).isZero();
    }

    @Test
    void theTypeFilterIsOptionalRepeatableAndValidated() throws Exception {
        for (var type : List.of(NotificationType.SYSTEM, NotificationType.ALERT, NotificationType.PLAN_SKIPPED))
            publisher.publish(NotificationRequest.of(type, "Thử " + type, null).to(staff.id()));
        String me = "/api/v1/notifications/me";
        assertThat(fixtures.api("GET", me, null, staff.token(), 200).path("totalElements").asLong()).isEqualTo(3);
        var two = fixtures.api("GET", me + "?type=SYSTEM&type=ALERT&unreadOnly=true", null, staff.token(), 200);
        assertThat(two.path("totalElements").asLong()).isEqualTo(2);
        assertThat(two.path("content").findValuesAsText("type")).containsExactlyInAnyOrder("SYSTEM", "ALERT");
        fixtures.response("GET", me + "?type=NOPE", null, staff.token(), 400);
    }
}
