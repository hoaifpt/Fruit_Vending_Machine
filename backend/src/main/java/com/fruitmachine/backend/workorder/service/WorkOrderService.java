package com.fruitmachine.backend.workorder.service;

import com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskSummary;
import java.util.function.Function;
import com.fruitmachine.backend.workorder.dto.DeclineWorkOrderRequest;
import com.fruitmachine.backend.workorder.dto.CheckOutRequest;
import org.springframework.data.domain.Sort;
import com.fruitmachine.backend.common.request.PageQuery;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fruitmachine.backend.audit.service.AuditActions;
import com.fruitmachine.backend.audit.service.AuditWriter;
import com.fruitmachine.backend.alert.entity.Alert;
import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.alert.enums.AlertStatus;
import com.fruitmachine.backend.alert.enums.AlertType;
import com.fruitmachine.backend.alert.repository.AlertRepository;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.common.request.TimeRange;
import com.fruitmachine.backend.dispense.enums.DispenseStatus;
import com.fruitmachine.backend.dispense.repository.DispenseCommandRepository;
import com.fruitmachine.backend.machine.entity.Machine;
import com.fruitmachine.backend.machine.enums.MachineStatus;
import com.fruitmachine.backend.machine.repository.MachineCommandLockRepository;
import com.fruitmachine.backend.machine.repository.MachineRepository;
import com.fruitmachine.backend.machine.service.MachineService;
import com.fruitmachine.backend.maintenance.enums.MaintenanceCommandStatus;
import com.fruitmachine.backend.maintenance.repository.MaintenanceCommandRepository;
import com.fruitmachine.backend.order.enums.OrderStatus;
import com.fruitmachine.backend.order.repository.OrderRepository;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.user.repository.UserRepository;
import com.fruitmachine.backend.workorder.dto.*;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import com.fruitmachine.backend.workorder.entity.WorkOrderAlert;
import com.fruitmachine.backend.workorder.entity.WorkOrderAlertId;
import com.fruitmachine.backend.workorder.entity.WorkOrderEvent;
import com.fruitmachine.backend.workorder.enums.*;
import com.fruitmachine.backend.workorder.event.WorkOrderNotice;
import com.fruitmachine.backend.workorder.repository.WorkOrderAlertRepository;
import com.fruitmachine.backend.workorder.repository.WorkOrderEventRepository;
import com.fruitmachine.backend.workorder.repository.WorkOrderRepository;
import jakarta.persistence.EntityManager;
import jakarta.validation.Valid;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/**
 * Work order lifecycle (issue #66). Lock order: machine command advisory lock and Machine row (check-in, check-out), Alert rows,
 * WorkOrder row. Every action writes exactly one work_order_events row; notifications are created after the commit (WorkOrderNotifier) and
 * never roll a work order back. STAFF sees only work orders assigned to them: anything else is 404, never 403. 409 messages
 * start with a code, e.g. {@code INVALID_WORK_ORDER_TRANSITION: ...}. Issue #109: the assignee accepts or declines, checks in (the machine
 * goes to MAINTENANCE) and checks out (DONE at once: linked alerts resolved, the machine back to ACTIVE unless someone else still works on
 * it). The photos of both belong to CheckInOutService.
 */
@Slf4j
@Service
@Validated
@RequiredArgsConstructor
public class WorkOrderService {
    public static final String INVALID_TRANSITION = "INVALID_WORK_ORDER_TRANSITION";
    public static final String STOP_MACHINE_REQUIRED = "STOP_MACHINE_REQUIRED";
    public static final String STALE_VERSION = "STALE_VERSION";
    public static final String MACHINE_INACTIVE = "MACHINE_INACTIVE";
    public static final String MACHINE_HAS_ACTIVE_ORDERS = "MACHINE_HAS_ACTIVE_ORDERS";
    public static final String MACHINE_COMMAND_IN_PROGRESS = "MACHINE_COMMAND_IN_PROGRESS";
    public static final String ALERT_ALREADY_HANDLED = "ALERT_ALREADY_HANDLED";
    public static final String ALERT_RESOLVED = "ALERT_RESOLVED";
    public static final String WORK_ORDER_NOT_IN_PROGRESS = "WORK_ORDER_NOT_IN_PROGRESS";
    static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_CODE_ATTEMPTS = 5;
    private static final Set<OrderStatus> ACTIVE_ORDERS = EnumSet.of(OrderStatus.PENDING_PAYMENT, OrderStatus.PAID, OrderStatus.DISPENSING);
    /** Assigned, not yet at the machine: the work can still be given back. */
    private static final Set<WorkOrderStatus> BEFORE_CHECK_IN = EnumSet.of(WorkOrderStatus.ASSIGNED, WorkOrderStatus.ACCEPTED);
    private static final Set<WorkOrderStatus> NOT_STARTED = EnumSet.of(WorkOrderStatus.OPEN, WorkOrderStatus.ASSIGNED, WorkOrderStatus.ACCEPTED);
    private static final Set<DispenseStatus> OPEN_DISPENSE = EnumSet.of(DispenseStatus.PENDING, DispenseStatus.SENT, DispenseStatus.ACKNOWLEDGED);
    private static final Set<AlertType> RESTOCK_ALERTS = EnumSet.of(AlertType.LOW_STOCK, AlertType.PRODUCT_EXPIRING, AlertType.PRODUCT_EXPIRED);
    /** Issue #158 (BE-4): machine faults (temperature, dispense failure, hardware faults incl. multiple bowls and controller faults) are incidents. */
    private static final Set<AlertType> INCIDENT_ALERTS = EnumSet.of(AlertType.HIGH_TEMPERATURE, AlertType.LOW_TEMPERATURE, AlertType.DISPENSE_FAILED,
            AlertType.HARDWARE_FAULT);

    private final WorkOrderRepository workOrders;
    private final WorkOrderEventRepository history;
    private final WorkOrderAlertRepository links;
    private final WorkOrderCodeGenerator codes;
    private final com.fruitmachine.backend.workorder.evidence.repository.WorkOrderChecklistItemRepository checklistItems;
    private final com.fruitmachine.backend.workorder.evidence.repository.WorkOrderAttachmentRepository attachments;
    private final com.fruitmachine.backend.workorder.evidence.service.EvidenceRules evidenceRules;
    // Providers, not lists: the typed workflows (restock) use this service themselves, so they are resolved on use.
    private final org.springframework.beans.factory.ObjectProvider<WorkOrderCompletionCheck> completionChecks;
    private final org.springframework.beans.factory.ObjectProvider<WorkOrderStartCheck> startChecks;
    private final org.springframework.beans.factory.ObjectProvider<WorkOrderCreationExtension> creationExtensions;
    private final org.springframework.beans.factory.ObjectProvider<WorkOrderSummaryProvider> summaryProviders;
    private final org.springframework.beans.factory.ObjectProvider<WorkOrderTaskHooks> taskHooks;
    private final MachineRepository machines;
    private final MachineCommandLockRepository machineLock;
    private final MachineService machineService;
    private final OrderRepository orders;
    private final DispenseCommandRepository dispenseCommands;
    private final MaintenanceCommandRepository maintenanceCommands;
    private final com.fruitmachine.backend.machine.repository.MachineSlotRepository machineSlots;
    private final com.fruitmachine.backend.machine.service.Gates gates;
    private final AlertRepository alerts;
    private final UserRepository users;
    private final ApplicationEventPublisher events;
    private final EntityManager entityManager;
    private final ObjectMapper json;
    private final Clock clock;
    private final AuditWriter auditWriter;
    private final WorkOrderChanges changes;
    private final com.fruitmachine.backend.alert.service.AlertAcknowledger acknowledger;

    // ---- creation ----

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    public WorkOrderResponse create(@Valid CreateWorkOrderRequest request) {
        User actor = actor();
        Machine machine = machines.findById(request.machineId()).orElseThrow(() -> new ResourceNotFoundException("Machine not found"));
        if (machine.getStatus() == MachineStatus.INACTIVE) throw conflict(MACHINE_INACTIVE, "work orders need an ACTIVE or MAINTENANCE machine");
        Instant now = now();
        requireFuture(request.dueAt(), now);
        boolean selfAssign = selfAssign(request.selfAssign(), request.assigneeId());
        User assignee = request.assigneeId() == null ? null : assignee(request.assigneeId());
        if (request.restockLines() != null && !request.restockLines().isEmpty() && request.type() != WorkOrderType.RESTOCK)
            throw new BadRequestException("restockLines are only for RESTOCK work orders");
        WorkOrder order = newWorkOrder(request.type(), WorkOrderSource.MANUAL, machine.getId(), request.title(), request.description(),
                request.priority(), request.dueAt(), actor, assignee);
        creationExtensions.orderedStream().forEach(extension -> extension.afterCreate(order, request));
        if (selfAssign) takeOver(order, actor);
        return response(order.getId());
    }

    /** Admin turns an alert into work: linked, the alert is acknowledged, defaults come from the alert. */
    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    public WorkOrderResponse createFromAlert(UUID alertId, @Valid CreateWorkOrderFromAlertRequest request) {
        User actor = actor();
        CreateWorkOrderFromAlertRequest body = request == null ? new CreateWorkOrderFromAlertRequest(null, null, null, null, null, null, null) : request;
        Alert alert = alerts.findForUpdateById(alertId).orElseThrow(() -> new ResourceNotFoundException("Alert not found"));
        if (alert.getStatus() == AlertStatus.RESOLVED) throw conflict(ALERT_RESOLVED, "the alert is already resolved");
        requireNotHandled(alert.getId(), null);
        Instant now = now();
        requireFuture(body.dueAt(), now);
        boolean selfAssign = selfAssign(body.selfAssign(), body.assigneeId());
        User assignee = body.assigneeId() == null ? null : assignee(body.assigneeId());
        WorkOrderType type = body.type() != null ? body.type() : RESTOCK_ALERTS.contains(alert.getType()) ? WorkOrderType.RESTOCK
                : INCIDENT_ALERTS.contains(alert.getType()) ? WorkOrderType.INCIDENT : WorkOrderType.MAINTENANCE;
        String title = body.title() != null ? body.title() : truncate(alert.getTitle(), 200);
        WorkOrderPriority priority = body.priority() != null ? body.priority() : WorkOrderPriority.of(alert.getSeverity());
        WorkOrder order = newWorkOrder(type, WorkOrderSource.ALERT, alert.getMachine().getId(), title, body.description(), priority, body.dueAt(), actor, assignee);
        link(order, alert);
        // Issue #93: default tasks from the alert (expired / jammed bowls of its slot).
        taskHooks.getObject().alertDefaults(order, alert, actor, true);
        acknowledger.acknowledge(alert, actor, true);
        if (selfAssign) takeOver(order, actor);
        return response(order.getId());
    }

    /** Issue #109 ("Tự làm"): the caller does the work themself; naming someone else at the same time is a contradiction. */
    private static boolean selfAssign(Boolean requested, UUID assigneeId) {
        if (!Boolean.TRUE.equals(requested)) return false;
        if (assigneeId != null) throw new BadRequestException("Send either selfAssign or assigneeId");
        return true;
    }

    /** A new OPEN work order goes to its creator, already accepted: ASSIGNED and ACCEPTED in the history. */
    private void takeOver(WorkOrder order, User actor) {
        User assignee = assignee(actor.getId());
        requireOperator(order, assignee);
        order.setAssignee(assignee);
        order.setStatus(WorkOrderStatus.ASSIGNED);
        workOrders.flush();
        record(order, WorkOrderEventType.ASSIGNED, WorkOrderStatus.OPEN, WorkOrderStatus.ASSIGNED, actor, null,
                JsonNodeFactory.instance.objectNode().put("assigneeId", actor.getId().toString()));
        accept(order, actor);
    }

    /**
     * Internal API for 4.5 schedules and 5.2 customer reports (no REST): created by the system (created_by NULL), unassigned, and
     * announced to every WORK_ORDER_MANAGE holder. Joins the caller's transaction.
     */
    @Transactional
    public WorkOrder createBySystem(WorkOrderType type, WorkOrderSource source, UUID machineId, String title, String description,
            WorkOrderPriority priority, Instant dueAt, List<UUID> alertIds) {
        return createBySystem(type, source, machineId, title, description, priority, dueAt, alertIds, true);
    }

    /**
     * @param announce Issue #162: false when the caller's own notification (the alert, the customer report) names the work order, so one event
     *                 rings the bell once (no WORK_ORDER_SYSTEM_CREATED)
     */
    @Transactional
    public WorkOrder createBySystem(WorkOrderType type, WorkOrderSource source, UUID machineId, String title, String description,
            WorkOrderPriority priority, Instant dueAt, List<UUID> alertIds, boolean announce) {
        if (source == WorkOrderSource.MANUAL) throw new IllegalArgumentException("System work orders are not MANUAL");
        if (source == WorkOrderSource.SCHEDULE) throw new IllegalArgumentException("SCHEDULE work orders come from a maintenance plan (createScheduled)");
        machines.findById(machineId).orElseThrow(() -> new ResourceNotFoundException("Machine not found"));
        WorkOrder order = newWorkOrder(type, source, machineId, title, description, priority, dueAt, null, null, w -> { }, announce);
        for (UUID alertId : alertIds == null ? List.<UUID>of() : alertIds) {
            Alert alert = alerts.findForUpdateById(alertId).orElseThrow(() -> new ResourceNotFoundException("Alert not found"));
            if (!alert.getMachine().getId().equals(machineId)) throw new BadRequestException("Alert belongs to another machine");
            requireNotHandled(alertId, order.getId());
            link(order, alert);
            taskHooks.getObject().alertDefaults(order, alert, null, false);
        }
        return order;
    }

    /**
     * Issue #158: the unfinished INCIDENT work order (source ALERT or CUSTOMER_REPORT) of the machine that already handles this problem: it has
     * an OPEN task on the slot, or it is linked to the DISPENSE_FAILED alert of the order. Locked; oldest first.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<WorkOrder> openIncidentFor(UUID machineId, UUID slotId, UUID orderId) {
        List<?> ids = entityManager.createNativeQuery("""
                SELECT w.id FROM work_orders w
                 WHERE w.machine_id = ?1 AND w.type = 'INCIDENT' AND w.source IN ('ALERT', 'CUSTOMER_REPORT') AND w.status IN ?2
                   AND ((CAST(?3 AS uuid) IS NOT NULL AND EXISTS (SELECT 1 FROM work_order_tasks t
                            WHERE t.work_order_id = w.id AND t.slot_id = CAST(?3 AS uuid) AND t.status = 'OPEN'))
                     OR (CAST(?4 AS uuid) IS NOT NULL AND EXISTS (SELECT 1 FROM work_order_alerts l JOIN alerts a ON a.id = l.alert_id
                            JOIN dispense_commands d ON a.dedupe_key = 'DISPENSE_FAILED:' || d.id
                            WHERE l.work_order_id = w.id AND d.order_id = CAST(?4 AS uuid))))
                 ORDER BY w.created_at, w.id LIMIT 1""")
                .setParameter(1, machineId).setParameter(2, WorkOrderStatus.UNFINISHED.stream().map(Enum::name).toList())
                .setParameter(3, slotId == null ? null : slotId.toString()).setParameter(4, orderId == null ? null : orderId.toString())
                .getResultList();
        return ids.stream().findFirst().map(id -> (UUID) id).flatMap(workOrders::findForUpdateById)
                .filter(w -> WorkOrderStatus.UNFINISHED.contains(w.getStatus()));
    }

    /** Issue #158: a column task of the system on a work order (nothing when it has one of that type on the slot). */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean addSystemTask(WorkOrder order, UUID slotId, com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType type) {
        return taskHooks.getObject().addSystemTask(order, slotId, type, null, false);
    }

    /**
     * A new alert whose problem put the machine in MAINTENANCE (e.g. a bowl stuck after NO_BOWL_DETECTED) gets a work order without
     * waiting for an Admin. It joins the machine's open ALERT work order (INCIDENT, or MAINTENANCE created before issue #134; OPEN, ASSIGNED,
     * ACCEPTED, IN_PROGRESS) with a system note; otherwise a new INCIDENT work order (issue #134, X6a) is created by the system
     * (created_by NULL, unassigned, priority from the severity, announced to every WORK_ORDER_MANAGE holder). The alert stays OPEN until
     * the work order has an assignee (issue #197).
     * Runs after the alert committed, in its own transaction; the Machine row lock serialises alerts of one machine.
     *
     * @return the work order now handling the alert; empty when the alert is resolved or already handled
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<WorkOrder> openForMachineStoppingAlert(UUID alertId) {
        UUID machineId = alerts.findDetailsById(alertId).map(alert -> alert.getMachine().getId()).orElse(null);
        if (machineId == null || machines.findForUpdateById(machineId).isEmpty()) return Optional.empty();
        Alert alert = alerts.findForUpdateById(alertId).orElseThrow();
        if (alert.getStatus() == AlertStatus.RESOLVED || !links.findActiveLinks(List.of(alertId)).isEmpty()) return Optional.empty();
        List<WorkOrder> open = workOrders.findOpenForMachine(machineId, List.of(WorkOrderType.INCIDENT, WorkOrderType.MAINTENANCE), WorkOrderSource.ALERT,
                WorkOrderStatus.DUE_TRACKED);
        // Issue #158: else an incident work order of a customer report that already has an OPEN task on the alert's slot.
        Optional<WorkOrder> target = !open.isEmpty() ? workOrders.findForUpdateById(open.get(0).getId())
                : alert.getSlotId() == null ? Optional.empty() : openIncidentFor(machineId, alert.getSlotId(), null);
        if (target.isPresent()) {
            WorkOrder order = target.get();
            link(order, alert);
            if (!order.isLegacyColumnScope()) taskHooks.getObject().alertDefaults(order, alert, null, false);
            WorkOrderPriority priority = WorkOrderPriority.of(alert.getSeverity());
            ObjectNode details = JsonNodeFactory.instance.objectNode().put("linkedAlertId", alert.getId().toString())
                    .put("alertType", alert.getType().name());
            if (alert.getErrorCode() != null) details.put("errorCode", alert.getErrorCode());
            if (priority.compareTo(order.getPriority()) > 0) {
                details.put("priority", priority.name()).put("previousPriority", order.getPriority().name());
                order.setPriority(priority);
            }
            // Issue #146: the note says what the new alert is about (e.g. the measured temperature, its range and time).
            recordSystemNote(order, "Cảnh báo mới: " + truncate(alert.getTitle(), 200) + (alert.getMessage() == null ? "" : " – " + truncate(alert.getMessage(), 500)),
                    details);
            // Issue #197 (ALERT-1): the work already has someone: acknowledged by whoever gave it to them.
            if (order.getAssignee() != null) acknowledger.acknowledge(alert, assigner(order), false);
            log.info("Alert {} linked to open work order {} of machine {}", alertId, order.getCode(), machineId);
            return Optional.of(order);
        }
        // Issue #162: the alert's notification names this work order (no separate "new work" notification).
        return Optional.of(createBySystem(WorkOrderType.INCIDENT, WorkOrderSource.ALERT, machineId, truncate(alert.getTitle(), 200),
                alert.getMessage(), WorkOrderPriority.of(alert.getSeverity()), null, List.of(alertId), false));
    }

    /** Who gave the work order to its assignee last; the assignee themself when nobody did (a maintenance plan). */
    private User assigner(WorkOrder order) {
        return history.findByWorkOrder(order.getId()).stream()
                .filter(e -> e.getActor() != null && e.getDetails() != null && e.getDetails().hasNonNull("assigneeId")
                        && (e.getType() == WorkOrderEventType.ASSIGNED || e.getType() == WorkOrderEventType.CREATED))
                .reduce((first, second) -> second).map(WorkOrderEvent::getActor).orElseGet(order::getAssignee);
    }

    /**
     * Issue #70: the work order of one maintenance plan occurrence, created by the system (created_by NULL) in the caller's transaction.
     * The unique indexes (plan, scheduledFor) and (plan, unfinished) make a duplicate fail with DataIntegrityViolationException.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public WorkOrder createScheduled(UUID planId, java.time.LocalDate scheduledFor, UUID machineId, String title, String description,
            WorkOrderPriority priority, Instant dueAt, UUID assigneeId) {
        User assignee = assigneeId != null && workOrders.canExecute(assigneeId) ? users.getReferenceById(assigneeId) : null;
        return newWorkOrder(WorkOrderType.MAINTENANCE, WorkOrderSource.SCHEDULE, machineId, title, description, priority, dueAt, null, assignee,
                order -> {
                    order.setMaintenancePlanId(planId);
                    order.setScheduledFor(scheduledFor);
                });
    }

    private WorkOrder newWorkOrder(WorkOrderType type, WorkOrderSource source, UUID machineId, String title, String description,
            WorkOrderPriority priority, Instant dueAt, User creator, User assignee) {
        return newWorkOrder(type, source, machineId, title, description, priority, dueAt, creator, assignee, order -> { });
    }

    private WorkOrder newWorkOrder(WorkOrderType type, WorkOrderSource source, UUID machineId, String title, String description,
            WorkOrderPriority priority, Instant dueAt, User creator, User assignee, java.util.function.Consumer<WorkOrder> customize) {
        return newWorkOrder(type, source, machineId, title, description, priority, dueAt, creator, assignee, customize, true);
    }

    /** @param announce Issue #162: false when the event that created it (an alert, a customer report) is notified itself, with the work order. */
    private WorkOrder newWorkOrder(WorkOrderType type, WorkOrderSource source, UUID machineId, String title, String description,
            WorkOrderPriority priority, Instant dueAt, User creator, User assignee, java.util.function.Consumer<WorkOrder> customize, boolean announce) {
        if (title == null || title.isBlank()) throw new BadRequestException("title is required");
        var order = new WorkOrder();
        order.setCode(newCode());
        order.setType(type);
        order.setSource(source);
        order.setMachineId(machineId);
        order.setTitle(title.strip());
        order.setDescription(description);
        order.setPriority(priority == null ? WorkOrderPriority.NORMAL : priority);
        order.setDueAt(dueAt);
        order.setCreatedBy(creator);
        order.setAssignee(assignee);
        order.setStatus(assignee == null ? WorkOrderStatus.OPEN : WorkOrderStatus.ASSIGNED);
        customize.accept(order);
        workOrders.saveAndFlush(order);
        entityManager.refresh(order);
        ObjectNode details = JsonNodeFactory.instance.objectNode().put("type", type.name()).put("source", source.name()).put("priority", order.getPriority().name());
        if (assignee != null) details.put("assigneeId", assignee.getId().toString());
        if (dueAt != null) details.put("dueAt", dueAt.toString());
        record(order, WorkOrderEventType.CREATED, null, order.getStatus(), creator, null, details);
        if (assignee != null) notice(order, WorkOrderNotice.Kind.ASSIGNED, creator);
        else if (creator == null && announce) notice(order, WorkOrderNotice.Kind.SYSTEM_CREATED, null);
        log.info("Work order {} ({}, {}) created for machine {}", order.getCode(), type, source, machineId);
        return order;
    }

    // ---- management ----

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    public WorkOrderResponse update(UUID id, @Valid UpdateWorkOrderRequest request) {
        User actor = actor();
        WorkOrder order = lock(id);
        requireVersion(order, request.version());
        requireUnfinished(order, "edit");
        ObjectNode changes = JsonNodeFactory.instance.objectNode();
        if (request.title() != null) {
            if (request.title().isBlank()) throw new BadRequestException("title must not be blank");
            change(changes, "title", order.getTitle(), request.title().strip());
            order.setTitle(request.title().strip());
        }
        if (request.description() != null) {
            String description = request.description().isBlank() ? null : request.description().strip();
            change(changes, "description", order.getDescription(), description);
            order.setDescription(description);
        }
        if (request.priority() != null) {
            change(changes, "priority", order.getPriority().name(), request.priority().name());
            order.setPriority(request.priority());
        }
        if (request.dueAt() != null && !request.dueAt().equals(order.getDueAt())) {
            requireFuture(request.dueAt(), now());
            change(changes, "dueAt", order.getDueAt() == null ? null : order.getDueAt().toString(), request.dueAt().toString());
            order.setDueAt(request.dueAt());
            // A new due time re-arms the overdue notification (and the due-soon one: its dedupe key carries the due time).
            order.setOverdueNotifiedAt(null);
        }
        if (changes.isEmpty()) return response(id);
        workOrders.flush();
        record(order, WorkOrderEventType.UPDATED, order.getStatus(), order.getStatus(), actor, null, changes);
        // Issue #106: the assignee is told that the work in their hands changed.
        if (order.getAssignee() != null) notice(order, WorkOrderNotice.Kind.UPDATED, actor);
        return response(id);
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    public WorkOrderResponse assign(UUID id, @Valid AssignWorkOrderRequest request) {
        User actor = actor();
        lockLinkedAlerts(id);
        WorkOrder order = lock(id);
        requireVersion(order, request.version());
        requireUnfinished(order, "assign");
        User assignee = assignee(request.assigneeId());
        requireOperator(order, assignee);
        User previous = order.getAssignee();
        if (previous != null && previous.getId().equals(assignee.getId())) return response(id);
        WorkOrderStatus before = order.getStatus();
        order.setAssignee(assignee);
        // IN_PROGRESS stays IN_PROGRESS when the work is handed over; before the check-in the new assignee has to accept it.
        if (before == WorkOrderStatus.OPEN || before == WorkOrderStatus.ACCEPTED) order.setStatus(WorkOrderStatus.ASSIGNED);
        if (before == WorkOrderStatus.ACCEPTED) order.setAcceptedAt(null);
        workOrders.flush();
        ObjectNode details = JsonNodeFactory.instance.objectNode().put("assigneeId", assignee.getId().toString());
        if (previous != null) details.put("previousAssigneeId", previous.getId().toString());
        record(order, WorkOrderEventType.ASSIGNED, before, order.getStatus(), actor, null, details);
        // Issue #197 (ALERT-1): someone is on it. Read again: an alert may have been linked before the work order was locked.
        lockLinkedAlerts(id).forEach(alert -> acknowledger.acknowledge(alert, actor, true));
        // Issue #106: on a reassignment the previous assignee is told the work is no longer theirs.
        if (previous != null) unassignedNotice(order, actor, previous.getId());
        notice(order, WorkOrderNotice.Kind.ASSIGNED, actor);
        return response(id);
    }

    /** Issue #93: tasks are column work; only someone who may operate the columns can take them. */
    private void requireOperator(WorkOrder order, User assignee) {
        if (taskHooks.getObject().hasTasks(order.getId())
                && workOrders.findUsersHolding(List.of(assignee.getId()), Permissions.MAINTENANCE_COMMAND_EXECUTE).isEmpty())
            throw new BadRequestException("ASSIGNEE_CANNOT_OPERATE: this work order has tasks; assign a user who may operate machine columns "
                    + "(MAINTENANCE_COMMAND_EXECUTE)");
    }

    /** Before the check-in only: ASSIGNED or ACCEPTED -> OPEN. */
    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    public WorkOrderResponse unassign(UUID id, @Valid VersionRequest request) {
        User actor = actor();
        WorkOrder order = lock(id);
        requireVersion(order, request.version());
        if (!BEFORE_CHECK_IN.contains(order.getStatus())) throw transition(order, "unassign");
        WorkOrderStatus before = order.getStatus();
        UUID previous = release(order);
        record(order, WorkOrderEventType.UNASSIGNED, before, WorkOrderStatus.OPEN, actor, null,
                JsonNodeFactory.instance.objectNode().put("previousAssigneeId", previous.toString()));
        unassignedNotice(order, actor, previous);
        return response(id);
    }

    /** The work order is nobody's again. @return the assignee who lost it */
    private UUID release(WorkOrder order) {
        UUID previous = order.getAssignee().getId();
        order.setAssignee(null);
        order.setAcceptedAt(null);
        order.setStatus(WorkOrderStatus.OPEN);
        workOrders.flush();
        return previous;
    }

    /** Links stay as history; a cancelled work order no longer handles its alerts. The machine status is not changed. */
    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    public WorkOrderResponse cancel(UUID id, @Valid CancelWorkOrderRequest request) {
        User actor = actor();
        WorkOrder order = lock(id);
        requireVersion(order, request.version());
        requireUnfinished(order, "cancel");
        cancel(order, actor, request.reason());
        // Issue #91: cancelling is allowed with a column open, but the caller is warned (columnOpen in the response).
        List<String> openColumns = machineSlots.findWithOpenGates(order.getMachineId()).stream().map(com.fruitmachine.backend.machine.entity.MachineSlot::getSlotCode).toList();
        return toResponses(List.of(workOrders.findDetailsById(id).orElseThrow()), openColumns.isEmpty() ? null : openColumns).getFirst();
    }

    private void cancel(WorkOrder order, User actor, String reason) {
        WorkOrderStatus before = order.getStatus();
        order.setStatus(WorkOrderStatus.CANCELLED);
        order.setCancelledAt(notBefore(now(), order.getCreatedAt()));
        order.setCancelledBy(actor);
        order.setCancelReason(reason);
        workOrders.flush();
        record(order, WorkOrderEventType.CANCELLED, before, WorkOrderStatus.CANCELLED, actor, reason, null);
        notice(order, WorkOrderNotice.Kind.CANCELLED, actor);
        events.publishEvent(new com.fruitmachine.backend.workorder.event.WorkOrderCancelledEvent(order.getId(), order.getMachineId(), order.getType()));
    }

    /**
     * Issue #197 (RPT-1): the work order of a rejected report, cancelled by whoever rejected it (no WORK_ORDER_MANAGE needed) unless the work has
     * begun or an unresolved alert is linked: the machine still has a problem.
     *
     * @param order locked by the caller, who checked its reports
     * @return false: left alone
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean cancelNotStarted(WorkOrder order, User actor, String reason) {
        if (!NOT_STARTED.contains(order.getStatus())
                || links.findLinkedAlerts(List.of(order.getId())).stream().anyMatch(alert -> !AlertStatus.RESOLVED.name().equals(alert.getStatus()))) return false;
        cancel(order, actor, truncate(reason, 500));
        return true;
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    public WorkOrderResponse linkAlert(UUID id, @Valid LinkAlertRequest request) {
        User actor = actor();
        Alert alert = alerts.findForUpdateById(request.alertId()).orElseThrow(() -> new ResourceNotFoundException("Alert not found"));
        WorkOrder order = lock(id);
        requireUnfinished(order, "link an alert to");
        if (!alert.getMachine().getId().equals(order.getMachineId())) throw new BadRequestException("The alert belongs to another machine");
        if (links.existsById(new WorkOrderAlertId(order.getId(), alert.getId()))) return response(id);
        if (alert.getStatus() == AlertStatus.RESOLVED) throw conflict(ALERT_RESOLVED, "the alert is already resolved");
        requireNotHandled(alert.getId(), order.getId());
        link(order, alert);
        record(order, WorkOrderEventType.UPDATED, order.getStatus(), order.getStatus(), actor, null,
                JsonNodeFactory.instance.objectNode().put("linkedAlertId", alert.getId().toString()));
        if (order.getAssignee() != null) acknowledger.acknowledge(alert, actor, true);
        return response(id);
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_MANAGE)
    public WorkOrderResponse unlinkAlert(UUID id, UUID alertId) {
        User actor = actor();
        WorkOrder order = lock(id);
        requireUnfinished(order, "unlink an alert from");
        var key = new WorkOrderAlertId(order.getId(), alertId);
        if (!links.existsById(key)) throw new ResourceNotFoundException("The alert is not linked to this work order");
        links.deleteById(key);
        links.flush();
        record(order, WorkOrderEventType.UPDATED, order.getStatus(), order.getStatus(), actor, null,
                JsonNodeFactory.instance.objectNode().put("unlinkedAlertId", alertId.toString()));
        return response(id);
    }

    // ---- execution ----

    /** Issue #109: the assignee takes the work: ASSIGNED -> ACCEPTED; again: unchanged. */
    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    public WorkOrderResponse accept(UUID id) {
        return accept(id, null);
    }

    /** Issue #124: a version, when given, must be the current one, also for a repeated accept. */
    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    public WorkOrderResponse accept(UUID id, Long version) {
        User actor = actor();
        WorkOrder order = lockAsAssignee(id, actor);
        if (version != null) requireVersion(order, version);
        if (order.getStatus() == WorkOrderStatus.ACCEPTED) return response(id);
        if (order.getStatus() != WorkOrderStatus.ASSIGNED) throw transition(order, "accept");
        accept(order, actor);
        return response(id);
    }

    private void accept(WorkOrder order, User actor) {
        order.setStatus(WorkOrderStatus.ACCEPTED);
        order.setAcceptedAt(notBefore(now(), order.getCreatedAt()));
        workOrders.flush();
        record(order, WorkOrderEventType.ACCEPTED, WorkOrderStatus.ASSIGNED, WorkOrderStatus.ACCEPTED, actor, null, null);
        notice(order, WorkOrderNotice.Kind.ACCEPTED, actor);
    }

    /** Issue #109: the assignee gives the work back before the check-in, with a reason the managers are told: -> OPEN. */
    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    public WorkOrderResponse decline(UUID id, @Valid DeclineWorkOrderRequest request) {
        User actor = actor();
        WorkOrder order = lockAsAssignee(id, actor);
        if (request.version() != null) requireVersion(order, request.version());
        if (!BEFORE_CHECK_IN.contains(order.getStatus())) throw transition(order, "decline");
        WorkOrderStatus before = order.getStatus();
        release(order);
        record(order, WorkOrderEventType.DECLINED, before, WorkOrderStatus.OPEN, actor, request.reason(),
                JsonNodeFactory.instance.objectNode().put("previousAssigneeId", actor.getId().toString()));
        events.publishEvent(new WorkOrderNotice(order.getId(), WorkOrderNotice.Kind.DECLINED, actor.getId(), actor.getId(), request.reason()));
        return response(id);
    }

    /**
     * Issue #109: ACCEPTED -> IN_PROGRESS by the assignee, at the machine. An ACTIVE machine goes to MAINTENANCE first, for every type; that
     * needs no active order and no unfinished dispense command. {@code photo} stores the check-in photo and describes it for the history.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public WorkOrderResponse checkIn(UUID id, String note, Long version, Boolean stopMachine, Function<WorkOrder, ObjectNode> photo) {
        User actor = actor();
        Machine machine = lockMachineOf(id);
        WorkOrder order = lockAsAssignee(id, actor);
        if (version != null) requireVersion(order, version);
        if (order.getStatus() != WorkOrderStatus.ACCEPTED) throw transition(order, "check in to");
        startChecks.orderedStream().filter(check -> check.supports(order.getType())).forEach(check -> check.check(order));
        if (machine.getStatus() == MachineStatus.INACTIVE) throw conflict(MACHINE_INACTIVE, "the machine is INACTIVE");
        // Issue #124: an INCIDENT may leave the machine selling (e.g. a screen fault); column work always needs it stopped.
        boolean stop = order.getType() != WorkOrderType.INCIDENT || !Boolean.FALSE.equals(stopMachine);
        if (!stop && taskHooks.getObject().summaries(List.of(order.getId())).getOrDefault(order.getId(), new WorkOrderTaskSummary(0, 0, 0)).open() > 0)
            throw conflict(STOP_MACHINE_REQUIRED, "this work order has column tasks; the machine must stop (stopMachine=true)");
        boolean stopped = false;
        if (stop && machine.getStatus() == MachineStatus.ACTIVE) {
            if (orders.existsByMachineIdAndStatusIn(machine.getId(), ACTIVE_ORDERS))
                throw conflict(MACHINE_HAS_ACTIVE_ORDERS, "a customer order is still open on this machine; retry within the reservation time (5 min)");
            if (dispenseCommands.existsByMachineIdAndStatusIn(machine.getId(), OPEN_DISPENSE))
                throw conflict(MACHINE_COMMAND_IN_PROGRESS, "a dispense command of this machine is not finished");
            stopped = machineService.enterMaintenanceBySystem(machine.getId(), "WORK_ORDER " + order.getCode());
        }
        Instant now = notBefore(now(), order.getCreatedAt());
        order.setStatus(WorkOrderStatus.IN_PROGRESS);
        order.setStartedAt(now);
        order.setCheckedInAt(now);
        workOrders.flush();
        ObjectNode details = photo.apply(order).put("machineStopped", stopped).put("stopMachine", stop).put("machineStatus", machine.getStatus().name());
        record(order, WorkOrderEventType.CHECKED_IN, WorkOrderStatus.ACCEPTED, WorkOrderStatus.IN_PROGRESS, actor, note, details);
        return response(id);
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_WORK_ORDER_EXECUTE)
    public WorkOrderResponse addNote(UUID id, @Valid WorkOrderNoteRequest request) {
        User actor = actor();
        WorkOrder order = lock(id);
        requireNoteAuthor(order, actor);
        requireUnfinished(order, "add a note to");
        record(order, WorkOrderEventType.NOTE, order.getStatus(), order.getStatus(), actor, request.note(), null);
        return response(id);
    }

    /**
     * Issue #109: IN_PROGRESS -> DONE by the assignee. Refused while a gate of the machine is open or a selling position is empty (issue #118), a maintenance command
     * runs, or the typed checks (tasks, restock variances) and the checklist of a planned work order are not met.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public WorkOrderResponse checkOut(UUID id, CheckOutRequest request, Function<WorkOrder, ObjectNode> photo) {
        User actor = actor();
        Machine machine = lockMachineOf(id);
        lockLinkedAlerts(id);
        WorkOrder order = lockAsAssignee(id, actor);
        if (request.version() != null) requireVersion(order, request.version());
        if (order.getStatus() != WorkOrderStatus.IN_PROGRESS) throw transition(order, "check out of");
        gates.requireReadyToSell(machine.getId());
        if (maintenanceCommands.existsByMachineIdAndStatusIn(machine.getId(), MaintenanceCommandStatus.UNFINISHED))
            throw conflict(MACHINE_COMMAND_IN_PROGRESS, "a maintenance command of this machine is not finished");
        completionChecks.orderedStream().filter(check -> check.supports(order.getType())).forEach(check -> check.check(order, request));
        evidenceRules.check(order);
        order.setResultNote(request.note());
        order.setCheckedOutAt(notBefore(now(), order.getStartedAt()));
        // A work order started before check-in existed.
        if (order.getCheckedInAt() == null) order.setCheckedInAt(order.getStartedAt());
        ObjectNode details = photo.apply(order).put("resolveLinkedAlerts", request.resolvesLinkedAlerts());
        finish(order, actor, actor, order.getCheckedOutAt(), WorkOrderEventType.CHECKED_OUT, request.note(), details, request.resolvesLinkedAlerts());
        notice(order, WorkOrderNotice.Kind.DONE, actor);
        return response(id);
    }

    /**
     * Every effect of finished work, in one place: linked alerts resolved, the typed summaries in the history, the machine back to ACTIVE
     * when nobody else works on it, then the after-commit followers (restock health check, plan next due date).
     *
     * @param actor null = the system
     */
    private void finish(WorkOrder order, User actor, User completedBy, Instant at, WorkOrderEventType type, String note, ObjectNode details) {
        finish(order, actor, completedBy, at, type, note, details, true);
    }

    /** @param resolveAlerts issue #124: false leaves the linked alerts open (the assignee said the problem remains) */
    private void finish(WorkOrder order, User actor, User completedBy, Instant at, WorkOrderEventType type, String note, ObjectNode details, boolean resolveAlerts) {
        List<String> resolved = new ArrayList<>();
        for (Alert alert : lockLinkedAlerts(order.getId())) {
            if (!resolveAlerts) break;
            if (alert.getStatus() == AlertStatus.RESOLVED) continue;
            alert.setStatus(AlertStatus.RESOLVED);
            alert.setResolvedAt(notBefore(at, alert.getTriggeredAt()));
            alert.setResolvedBy(actor);
            alert.setResolutionNote("Đã xử lý qua phiếu " + order.getCode());
            resolved.add(alert.getId().toString());
        }
        alerts.flush();
        WorkOrderStatus before = order.getStatus();
        order.setStatus(WorkOrderStatus.DONE);
        order.setCompletedAt(at);
        order.setCompletedBy(completedBy);
        workOrders.flush();
        details.set("resolvedAlertIds", json.valueToTree(resolved));
        completionChecks.orderedStream().filter(check -> check.supports(order.getType())).forEach(check -> check.summarize(order, details));
        details.put("machineActivated", reactivate(order));
        record(order, type, before, WorkOrderStatus.DONE, actor, note, details);
        events.publishEvent(new com.fruitmachine.backend.workorder.event.WorkOrderCompletedEvent(order.getId(), order.getMachineId(), order.getType()));
    }

    /** The last one to finish gives the machine back; never with a gate open. */
    private boolean reactivate(WorkOrder order) {
        UUID machineId = order.getMachineId();
        if (workOrders.existsByMachineIdAndStatusIn(machineId, EnumSet.of(WorkOrderStatus.IN_PROGRESS))
                || gates.anyOpen(machineId)) return false;
        return machineService.activateBySystem(machineId, "WORK_ORDER " + order.getCode());
    }

    /** Machine before WorkOrder, the same order as order creation (which reads the machine with a share lock). */
    private Machine lockMachineOf(UUID workOrderId) {
        UUID machineId = workOrders.findMachineIdById(workOrderId).orElseThrow(WorkOrderService::missing);
        machineLock.acquire(machineId);
        return machines.findForUpdateById(machineId).orElseThrow();
    }

    /** Alert rows before the WorkOrder row, in id order. */
    private List<Alert> lockLinkedAlerts(UUID workOrderId) {
        return links.findAlertIds(workOrderId).stream().sorted().map(alertId -> alerts.findForUpdateById(alertId).orElseThrow()).toList();
    }

    /** Accepting, declining, checking in and out are the assignee's own statements: a manager takes the work order first (issue #132: 403 NOT_ASSIGNEE). */
    private WorkOrder lockAsAssignee(UUID id, User actor) {
        WorkOrder order = lock(id);
        WorkOrderAccess.requireAssignee(order, actor.getId());
        return order;
    }

    // ---- review step removed (issue #109) ----

    @Transactional(readOnly = true)
    public List<UUID> pendingReviewIds() {
        return workOrders.findIdsByStatus(WorkOrderStatus.PENDING_REVIEW);
    }

    /** A work order submitted before #109 and never reviewed becomes DONE by the system; the submitter stays the one who did it. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean finishPendingReview(UUID id) {
        lockMachineOf(id);
        lockLinkedAlerts(id);
        WorkOrder order = workOrders.findForUpdateById(id).orElseThrow(WorkOrderService::missing);
        if (order.getStatus() != WorkOrderStatus.PENDING_REVIEW) return false;
        finish(order, null, order.getSubmittedBy(), notBefore(now(), order.getSubmittedAt()), WorkOrderEventType.AUTO_APPROVED,
                "Auto-approved: review step removed (V36)", JsonNodeFactory.instance.objectNode());
        return true;
    }

    // ---- internal API for typed work (issue #68) ----

    /**
     * Locks a work order for an action by the current user (visibility and executor rules of the lifecycle) and returns it. Callers
     * that also lock Machine / Slot rows take those first.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public WorkOrder lockForExecution(UUID id) {
        WorkOrder order = lock(id);
        requireExecutor(order, actor());
        return order;
    }

    /** Locks a work order for planning by a manager; finished work orders are 409. */
    @Transactional(propagation = Propagation.MANDATORY)
    public WorkOrder lockForPlanning(UUID id) {
        WorkOrder order = workOrders.findForUpdateById(id).orElseThrow(WorkOrderService::missing);
        requireUnfinished(order, "plan");
        return order;
    }

    /** Issue #82: an action of the executor that needs the work order IN_PROGRESS (photos, checklist ticks); 409 WORK_ORDER_NOT_IN_PROGRESS. */
    @Transactional(propagation = Propagation.MANDATORY)
    public WorkOrder lockInProgress(UUID id) {
        WorkOrder order = lockForExecution(id);
        if (order.getStatus() != WorkOrderStatus.IN_PROGRESS)
            throw conflict(WORK_ORDER_NOT_IN_PROGRESS, "only an IN_PROGRESS work order takes this (status " + order.getStatus() + ")");
        return order;
    }

    /** Issue #82: the checklist of a work order changes only before the work starts (before the check-in), with the current version. */
    @Transactional(propagation = Propagation.MANDATORY)
    public WorkOrder lockForChecklist(UUID id, Long version) {
        WorkOrder order = lock(id);
        requireVersion(order, version);
        if (order.getStatus() != WorkOrderStatus.OPEN && !BEFORE_CHECK_IN.contains(order.getStatus())) throw transition(order, "change the checklist of");
        return order;
    }

    /** Issue #82: a work order the current user may see (404 otherwise), for reads of its evidence. */
    @Transactional(propagation = Propagation.MANDATORY)
    public WorkOrder findVisible(UUID id) {
        WorkOrder order = workOrders.findDetailsById(id).orElseThrow(WorkOrderService::missing);
        requireVisible(order);
        return order;
    }

    /** Issue #82: a history row of an evidence action (attachment, checklist), with the current user as actor and no status change. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordEvent(WorkOrder order, WorkOrderEventType type, String note, JsonNode details) {
        record(order, type, order.getStatus(), order.getStatus(), actor(), note, details);
    }

    /** Issue #93: a task history row with a given actor (null: the system), no status change. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordTaskEvent(WorkOrder order, WorkOrderEventType type, User actor, String note, JsonNode details) {
        record(order, type, order.getStatus(), order.getStatus(), actor, note, details);
    }

    /** A history row written by a typed workflow (e.g. a restock load), with the current user as actor. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordNote(WorkOrder order, String note, JsonNode details) {
        record(order, WorkOrderEventType.NOTE, order.getStatus(), order.getStatus(), actor(), note, details);
    }

    /** Issue #118: the same for work done by {@code actor} and confirmed by the machine, outside a request. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordNote(WorkOrder order, User actor, String note, JsonNode details) {
        record(order, WorkOrderEventType.NOTE, order.getStatus(), order.getStatus(), actor, note, details);
    }

    /** Issue #74: a history row written by the system (no actor), e.g. a customer report joining this work order. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordSystemNote(WorkOrder order, String note, JsonNode details) {
        record(order, WorkOrderEventType.NOTE, order.getStatus(), order.getStatus(), null, note, details);
    }

    /** Links alerts on behalf of the current user; alerts already handled by another unfinished work order or resolved are skipped. */
    @Transactional(propagation = Propagation.MANDATORY)
    public int linkAlertsQuietly(UUID id, Collection<UUID> alertIds) {
        int linked = 0;
        for (UUID alertId : alertIds.stream().sorted().toList()) {
            Alert alert = alerts.findForUpdateById(alertId).orElse(null);
            if (alert == null || alert.getStatus() == AlertStatus.RESOLVED || !links.findActiveLinks(List.of(alertId)).isEmpty()) continue;
            WorkOrder order = workOrders.findById(id).orElseThrow(WorkOrderService::missing);
            if (!alert.getMachine().getId().equals(order.getMachineId())) continue;
            link(order, alert);
            acknowledger.acknowledge(alert, actor(), true);
            linked++;
        }
        return linked;
    }

    // ---- overdue ----

    @Transactional(readOnly = true)
    public List<UUID> overdueIds(Instant now, int limit) {
        return workOrders.findOverdueIds(now, WorkOrderStatus.DUE_TRACKED, PageRequest.of(0, limit));
    }

    /** Once per due time: the assignee (or the managers when unassigned) is told, an OVERDUE event is written. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean markOverdue(UUID id, Instant now) {
        WorkOrder order = workOrders.findForUpdateById(id).orElse(null);
        if (order == null || !WorkOrderStatus.DUE_TRACKED.contains(order.getStatus()) || order.getOverdueNotifiedAt() != null || order.getDueAt() == null
                || !order.getDueAt().isBefore(now)) return false;
        order.setOverdueNotifiedAt(now);
        workOrders.flush();
        record(order, WorkOrderEventType.OVERDUE, order.getStatus(), order.getStatus(), null, null,
                JsonNodeFactory.instance.objectNode().put("dueAt", order.getDueAt().toString()));
        notice(order, WorkOrderNotice.Kind.OVERDUE, null);
        return true;
    }

    /**
     * Issue #106: work orders with an assignee, accepted or not, due between {@code now} and {@code now + before}: each assignee is
     * told once per due time (the dedupe key carries it, so a new due time re-arms it). Called by WorkOrderOverdueJob.
     *
     * @return work orders announced (repeats included; the publisher drops repeats)
     */
    @Transactional
    public int announceDueSoon(Instant now, java.time.Duration before) {
        var due = workOrders.findDueSoon(now, now.plus(before), List.of(WorkOrderStatus.ASSIGNED, WorkOrderStatus.ACCEPTED, WorkOrderStatus.IN_PROGRESS));
        for (WorkOrder order : due) notice(order, WorkOrderNotice.Kind.DUE_SOON, null);
        return due.size();
    }

    // ---- reads ----

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_WORK_ORDER_READ_ALL)
    public WorkOrderPageResponse list(List<WorkOrderStatus> statuses, WorkOrderType type, WorkOrderSource source, UUID machineId, UUID assigneeId,
            WorkOrderPriority priority, boolean overdue, Instant from, Instant to, UUID maintenancePlanId, int page, int size) {
        return search(statuses, type, source, machineId, assigneeId, priority, overdue, from, to, maintenancePlanId, page, size);
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_WORK_ORDER_READ_ASSIGNED)
    public WorkOrderPageResponse mine(List<WorkOrderStatus> statuses, boolean overdue, int page, int size) {
        return search(statuses, null, null, null, actorId(), null, overdue, null, null, null, page, size);
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_WORK_ORDER_READ_ASSIGNED)
    public WorkOrderResponse get(UUID id) {
        WorkOrder order = workOrders.findDetailsById(id).orElseThrow(WorkOrderService::missing);
        requireVisible(order);
        return toResponses(List.of(order)).getFirst();
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_WORK_ORDER_READ_ASSIGNED)
    public WorkOrderEventPageResponse events(UUID id, int page, int size, String sort) {
        var pageable = PageQuery.of(page, size, sort, "createdAt,asc", Set.of("createdAt", "type"), Sort.by("id"));
        WorkOrder order = workOrders.findDetailsById(id).orElseThrow(WorkOrderService::missing);
        requireVisible(order);
        var result = history.findPageByWorkOrder(id, pageable);
        return new WorkOrderEventPageResponse(result.getContent().stream().map(e -> new WorkOrderEventResponse(e.getId(), e.getType(), e.getStatusBefore(), e.getStatusAfter(),
                user(e.getActor()), e.getNote(), e.getDetails() == null ? null : json.convertValue(e.getDetails(), Map.class), e.getCreatedAt())).toList(),
                page, size, result.getTotalElements(), result.getTotalPages());
    }

    private WorkOrderPageResponse search(List<WorkOrderStatus> statuses, WorkOrderType type, WorkOrderSource source, UUID machineId, UUID assigneeId,
            WorkOrderPriority priority, boolean overdue, Instant from, Instant to, UUID maintenancePlanId, int page, int size) {
        TimeRange.checkPage(page, size, MAX_PAGE_SIZE);
        TimeRange range = TimeRange.of(from, to);
        Collection<WorkOrderStatus> wanted = statuses == null || statuses.isEmpty() ? EnumSet.allOf(WorkOrderStatus.class) : EnumSet.copyOf(statuses);
        var result = workOrders.search(wanted, type, source, machineId, assigneeId, priority, overdue, now(), WorkOrderStatus.DUE_TRACKED,
                range.from(), range.to(), maintenancePlanId, PageRequest.of(page, size));
        return new WorkOrderPageResponse(toResponses(result.getContent()), page, size, result.getTotalElements(), result.getTotalPages());
    }

    // ---- helpers ----

    private WorkOrderResponse response(UUID id) {
        return toResponses(List.of(workOrders.findDetailsById(id).orElseThrow())).getFirst();
    }

    private List<WorkOrderResponse> toResponses(List<WorkOrder> page) {
        return toResponses(page, null);
    }

    private List<WorkOrderResponse> toResponses(List<WorkOrder> page, List<String> columnOpen) {
        if (page.isEmpty()) return List.of();
        Map<UUID, List<WorkOrderResponse.WorkOrderLinkedAlert>> linked = links.findLinkedAlerts(page.stream().map(WorkOrder::getId).toList()).stream()
                .collect(Collectors.groupingBy(WorkOrderAlertRepository.LinkedAlert::getWorkOrderId, LinkedHashMap::new,
                        Collectors.mapping(l -> new WorkOrderResponse.WorkOrderLinkedAlert(l.getAlertId(), AlertType.valueOf(l.getType()),
                                AlertSeverity.valueOf(l.getSeverity()), AlertStatus.valueOf(l.getStatus()), l.getTitle()), Collectors.toList())));
        Map<UUID, WorkOrderRestockSummary> restock = new HashMap<>();
        List<UUID> restockIds = page.stream().filter(w -> w.getType() == WorkOrderType.RESTOCK).map(WorkOrder::getId).toList();
        if (!restockIds.isEmpty()) summaryProviders.orderedStream().forEach(provider -> restock.putAll(provider.restockSummaries(restockIds)));
        Map<UUID, List<WorkOrderResponse.WorkOrderLinkedReport>> reports = new HashMap<>();
        List<UUID> ids = page.stream().map(WorkOrder::getId).toList();
        summaryProviders.orderedStream().forEach(provider -> reports.putAll(provider.customerReports(ids)));
        Map<UUID, Long> photos = attachments.countChecklistPhotos(ids).stream().collect(Collectors.toMap(
                com.fruitmachine.backend.workorder.evidence.repository.WorkOrderAttachmentRepository.ChecklistPhotoCount::getChecklistItemId,
                com.fruitmachine.backend.workorder.evidence.repository.WorkOrderAttachmentRepository.ChecklistPhotoCount::getCount));
        Map<UUID, List<WorkOrderChecklistItemResponse>> checklists = checklistItems.findByWorkOrderIds(ids).stream().collect(Collectors.groupingBy(
                com.fruitmachine.backend.workorder.evidence.entity.WorkOrderChecklistItem::getWorkOrderId, LinkedHashMap::new, Collectors.mapping(
                        i -> new WorkOrderChecklistItemResponse(i.getId(), i.getPosition(), i.getLabel(), i.isRequired(), i.isPhotoRequired(), i.isChecked(),
                                i.getCheckedAt(), user(i.getCheckedBy()), i.getNote(), photos.getOrDefault(i.getId(), 0L)), Collectors.toList())));
        List<UUID> assignees = page.stream().filter(w -> w.getAssignee() != null).map(w -> w.getAssignee().getId()).distinct().toList();
        Set<UUID> operators = assignees.isEmpty() ? Set.of()
                : new HashSet<>(workOrders.findUsersHolding(assignees, com.fruitmachine.backend.security.permission.Permissions.MAINTENANCE_COMMAND_EXECUTE));
        Instant now = now();
        Map<UUID, com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskSummary> taskSummaries = taskHooks.getObject().summaries(ids);
        return page.stream().map(w -> new WorkOrderResponse(w.getId(), w.getCode(), w.getType(), w.getSource(), w.getMachineId(), w.getMachine().getCode(),
                w.getMachine().getName(), w.getMachine().getStatus(), w.getTitle(), w.getDescription(), w.getPriority(), w.getStatus(), user(w.getAssignee()),
                w.getAssignee() == null ? null : operators.contains(w.getAssignee().getId()), user(w.getCreatedBy()),
                w.getDueAt(), w.getDueAt() != null && WorkOrderStatus.DUE_TRACKED.contains(w.getStatus()) && w.getDueAt().isBefore(now), w.getAcceptedAt(), w.getStartedAt(),
                w.getCheckedInAt(), w.getCheckedOutAt(), w.getCompletedAt(),
                user(w.getCompletedBy()), w.getResultNote(), w.getCancelledAt(), user(w.getCancelledBy()), w.getCancelReason(),
                linked.getOrDefault(w.getId(), List.of()),
                reports.getOrDefault(w.getId(), List.of()),
                w.getType() == WorkOrderType.RESTOCK ? restock.getOrDefault(w.getId(), new WorkOrderRestockSummary(0, 0, 0, 0)) : null,
                w.getMaintenancePlan() == null ? null : new WorkOrderResponse.WorkOrderPlan(w.getMaintenancePlan().getId(), w.getMaintenancePlan().getTitle()),
                w.getScheduledFor(),
                w.getSubmittedAt(), user(w.getSubmittedBy()), w.getReviewedAt(), user(w.getReviewedBy()), w.getReviewNote(), w.getRejectionCount(),
                checklists.getOrDefault(w.getId(), List.of()),
                taskSummaries.getOrDefault(w.getId(), new com.fruitmachine.backend.workorder.task.dto.WorkOrderTaskSummary(0, 0, 0)),
                w.isLegacyColumnScope(),
                columnOpen,
                w.getVersion(), w.getCreatedAt(), w.getUpdatedAt())).toList();
    }

    public static WorkOrderResponse.WorkOrderUser user(User user) {
        return user == null ? null : new WorkOrderResponse.WorkOrderUser(user.getId(), user.getFullName());
    }

    private WorkOrder lock(UUID id) {
        WorkOrder order = workOrders.findForUpdateById(id).orElseThrow(WorkOrderService::missing);
        requireVisible(order);
        return order;
    }

    /** Without READ_ALL a work order assigned to someone else does not exist for the caller. */
    private void requireVisible(WorkOrder order) {
        if (has(Permissions.WORK_ORDER_READ_ALL)) return;
        if (order.getAssignee() == null || !order.getAssignee().getId().equals(actorId())) throw missing();
    }

    /** Issue #132: only the assignee executes; an Administrator reassigns the work order to themself to take over. */
    private void requireExecutor(WorkOrder order, User actor) {
        WorkOrderAccess.requireAssignee(order, actor.getId());
    }

    /** Issue #132: a note is also a management action: the assignee or a holder of WORK_ORDER_MANAGE. */
    private void requireNoteAuthor(WorkOrder order, User actor) {
        if (has(Permissions.WORK_ORDER_MANAGE)) return;
        WorkOrderAccess.requireAssignee(order, actor.getId());
    }

    private static void requireVersion(WorkOrder order, Long version) {
        if (!order.getVersion().equals(version)) throw conflict(STALE_VERSION, "the work order was changed meanwhile; reload it and try again");
    }

    private static void requireUnfinished(WorkOrder order, String action) {
        if (order.getStatus().finished()) throw transition(order, action);
    }

    private void requireNotHandled(UUID alertId, UUID except) {
        for (var active : links.findActiveLinks(List.of(alertId))) {
            if (except != null && active.getWorkOrderId().equals(except)) continue;
            throw conflict(ALERT_ALREADY_HANDLED, "the alert is handled by work order " + active.getCode() + " (" + active.getWorkOrderId() + ")");
        }
    }

    private void link(WorkOrder order, Alert alert) {
        links.saveAndFlush(new WorkOrderAlert(new WorkOrderAlertId(order.getId(), alert.getId())));
    }

    private User assignee(UUID userId) {
        if (!workOrders.canExecute(userId))
            throw BadRequestException.field("assigneeId", com.fruitmachine.backend.common.error.ErrorCode.ASSIGNEE_INVALID, java.util.Map.of(), "assigneeId must be an ACTIVE user holding WORK_ORDER_EXECUTE");
        return users.getReferenceById(userId);
    }

    private static void requireFuture(Instant dueAt, Instant now) {
        if (dueAt != null && dueAt.isBefore(now)) throw new BadRequestException("dueAt must not be in the past");
    }

    private void record(WorkOrder order, WorkOrderEventType type, WorkOrderStatus before, WorkOrderStatus after, User actor, String note, JsonNode details) {
        var event = new WorkOrderEvent();
        event.setWorkOrderId(order.getId());
        event.setType(type);
        event.setStatusBefore(before);
        event.setStatusAfter(after);
        event.setActor(actor);
        event.setNote(note);
        event.setDetails(details);
        history.save(event);
        history.flush();
        audit(order, type, before, after, actor, note, details);
        // Issue #185: ASSIGNED, UNASSIGNED and DECLINED name who had the work order before.
        String previous = details == null ? null : details.path("previousAssigneeId").asText(null);
        changes.changed(order, previous == null ? null : UUID.fromString(previous));
    }

    /**
     * Issue #137: the audit_logs row of an action on the work order or one of its tasks, in the same transaction as its history row. Small
     * snapshots only (ids, codes, statuses, counts; text cut to 200 characters; photos by media id). Notes, photos, checklist ticks and overdue
     * reminders are not audited (the work order history keeps them). {@code actor} null: the system.
     */
    private void audit(WorkOrder order, WorkOrderEventType type, WorkOrderStatus before, WorkOrderStatus after, User actor, String note, JsonNode details) {
        JsonNode d = details == null ? JsonNodeFactory.instance.objectNode() : details;
        ObjectNode from = JsonNodeFactory.instance.objectNode(), to = JsonNodeFactory.instance.objectNode();
        String action;
        String entityType = AuditActions.WORK_ORDER;
        UUID entityId = order.getId();
        switch (type) {
            case CREATED -> {
                action = AuditActions.WORK_ORDER_CREATED;
                from = null;
                to.put("code", order.getCode()).put("type", order.getType().name()).put("source", order.getSource().name())
                        .put("machineId", order.getMachineId().toString()).put("priority", order.getPriority().name())
                        .put("assigneeId", order.getAssignee() == null ? null : order.getAssignee().getId().toString())
                        .put("dueAt", order.getDueAt() == null ? null : order.getDueAt().toString()).put("status", after.name());
            }
            case UPDATED -> {
                if (d.has("taskId")) {
                    action = AuditActions.WORK_ORDER_TASK_UPDATED;
                    entityType = AuditActions.WORK_ORDER_TASK;
                    entityId = UUID.fromString(d.path("taskId").asText());
                    task(d, to);
                    from.put("instructions", AuditWriter.text(d.path("from").isNull() ? null : d.path("from").asText(null)));
                    to.put("instructions", AuditWriter.text(d.path("to").isNull() ? null : d.path("to").asText(null)));
                } else if (d.has("linkedAlertId")) {
                    action = AuditActions.WORK_ORDER_ALERT_LINKED;
                    from = null;
                    to.put("alertId", d.path("linkedAlertId").asText());
                } else if (d.has("unlinkedAlertId")) {
                    action = AuditActions.WORK_ORDER_ALERT_UNLINKED;
                    from.put("alertId", d.path("unlinkedAlertId").asText());
                    to = null;
                } else {
                    action = AuditActions.WORK_ORDER_UPDATED;
                    var fields = d.fields();
                    while (fields.hasNext()) {
                        var field = fields.next();
                        JsonNode value = field.getValue();
                        if (value.isObject() && value.has("to")) {
                            from.put(field.getKey(), AuditWriter.text(value.path("from").isNull() ? null : value.path("from").asText(null)));
                            to.put(field.getKey(), AuditWriter.text(value.path("to").isNull() ? null : value.path("to").asText(null)));
                        } else if (value.isArray()) {
                            to.put(field.getKey(), value.size());
                        } else {
                            to.put(field.getKey(), AuditWriter.text(value.isNull() ? null : value.asText()));
                        }
                    }
                }
            }
            case ASSIGNED, UNASSIGNED -> {
                action = type == WorkOrderEventType.ASSIGNED ? AuditActions.WORK_ORDER_ASSIGNED : AuditActions.WORK_ORDER_UNASSIGNED;
                from.put("status", before == null ? null : before.name());
                to.put("status", after.name()).put("assigneeId", order.getAssignee() == null ? null : order.getAssignee().getId().toString());
            }
            case ACCEPTED, DECLINED, CANCELLED -> {
                action = type == WorkOrderEventType.ACCEPTED ? AuditActions.WORK_ORDER_ACCEPTED
                        : type == WorkOrderEventType.DECLINED ? AuditActions.WORK_ORDER_DECLINED : AuditActions.WORK_ORDER_CANCELLED;
                from.put("status", before == null ? null : before.name());
                to.put("status", after.name());
                if (type != WorkOrderEventType.ACCEPTED) to.put("reason", AuditWriter.text(note));
            }
            case CHECKED_IN -> {
                action = AuditActions.WORK_ORDER_CHECKED_IN;
                from.put("status", before == null ? null : before.name());
                to.put("status", after.name()).put("machineStatus", d.path("machineStatus").asText(null)).put("stopMachine", d.path("stopMachine").asBoolean())
                        .put("photoMediaId", d.path("mediaId").asText(null));
            }
            case CHECKED_OUT -> {
                action = AuditActions.WORK_ORDER_CHECKED_OUT;
                from.put("status", before == null ? null : before.name());
                to.put("status", after.name()).put("machineActivated", d.path("machineActivated").asBoolean());
                var photos = to.putArray("photoMediaIds");
                if (d.path("attachments").isArray()) d.path("attachments").forEach(a -> photos.add(a.path("mediaId").asText()));
                else if (d.has("mediaId")) photos.add(d.path("mediaId").asText());
                to.set("resolvedAlertIds", d.path("resolvedAlertIds").isArray() ? d.path("resolvedAlertIds").deepCopy() : JsonNodeFactory.instance.arrayNode());
                int variances = 0;
                for (JsonNode line : d.path("restock").path("lines")) if (line.path("variance").asInt() != 0) variances++;
                to.put("varianceLines", variances);
            }
            case TASK_ADDED, TASK_REMOVED, TASK_DONE, TASK_SKIPPED, TASK_REOPENED, TASK_INSPECTED, TASK_RESULT -> {
                if (!d.has("taskId")) return;
                entityType = AuditActions.WORK_ORDER_TASK;
                entityId = UUID.fromString(d.path("taskId").asText());
                action = switch (type) {
                    case TASK_ADDED -> AuditActions.WORK_ORDER_TASK_ADDED;
                    case TASK_REMOVED -> AuditActions.WORK_ORDER_TASK_DELETED;
                    case TASK_DONE -> AuditActions.WORK_ORDER_TASK_DONE;
                    case TASK_SKIPPED -> AuditActions.WORK_ORDER_TASK_SKIPPED;
                    case TASK_REOPENED -> AuditActions.WORK_ORDER_TASK_REOPENED;
                    case TASK_INSPECTED -> AuditActions.WORK_ORDER_TASK_INSPECTED;
                    default -> AuditActions.WORK_ORDER_TASK_RESULT;
                };
                task(d, to);
                to.put("workOrderId", order.getId().toString());
                switch (type) {
                    case TASK_ADDED -> { from = null; to.put("status", "OPEN"); }
                    case TASK_REMOVED -> { from = to; to = null; }
                    case TASK_DONE -> to.put("status", "DONE").put("automatic", d.path("automatic").asBoolean());
                    case TASK_SKIPPED -> to.put("status", "SKIPPED").put("reason", AuditWriter.text(note));
                    case TASK_REOPENED -> to.put("status", "OPEN");
                    case TASK_INSPECTED -> to.put("inspectedCount", d.path("count").asInt()).put("note", AuditWriter.text(note));
                    default -> to.put("status", "DONE").put("expectedCount", d.path("expected").asInt()).put("reportedCount", d.path("reported").asInt())
                            .put("note", AuditWriter.text(note)).put("countMismatch", d.path("countMismatch").asBoolean());
                }
                if (from != null && from.isEmpty()) from = null;
            }
            default -> {
                return;
            }
        }
        auditWriter.writeAs(actor, action, entityType, entityId, from, to, actor != null);
    }

    /** The task's identity in a snapshot. */
    private static void task(JsonNode details, ObjectNode into) {
        into.put("slotCode", details.path("slotCode").asText(null)).put("type", details.path("type").asText(null))
                .put("reasonHint", details.path("reasonHint").isNull() ? null : details.path("reasonHint").asText(null));
    }

    private void notice(WorkOrder order, WorkOrderNotice.Kind kind, User actor) {
        events.publishEvent(new WorkOrderNotice(order.getId(), kind, actor == null ? null : actor.getId()));
    }

    private void unassignedNotice(WorkOrder order, User actor, UUID previousAssigneeId) {
        events.publishEvent(new WorkOrderNotice(order.getId(), WorkOrderNotice.Kind.UNASSIGNED, actor.getId(), previousAssigneeId, null));
    }

    private static void change(ObjectNode changes, String field, String from, String to) {
        if (Objects.equals(from, to)) return;
        changes.set(field, JsonNodeFactory.instance.objectNode().put("from", from).put("to", to));
    }

    private String newCode() {
        for (int attempt = 0; attempt < MAX_CODE_ATTEMPTS; attempt++) {
            String code = codes.generate();
            if (!workOrders.existsByCode(code)) return code;
        }
        throw new ConflictException("Could not allocate a unique work order code");
    }

    private User actor() {
        return users.findById(actorId()).orElseThrow(() -> new ResourceNotFoundException("Actor not found"));
    }

    private static UUID actorId() {
        return ((AuthenticatedUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal()).getId();
    }

    private static boolean has(String authority) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority).anyMatch(authority::equals);
    }

    private static ConflictException transition(WorkOrder order, String action) {
        return conflict(INVALID_TRANSITION, "cannot " + action + " a " + order.getStatus() + " work order");
    }

    private static ConflictException conflict(String code, String message) {
        return new ConflictException(code + ": " + message);
    }

    private static ResourceNotFoundException missing() {
        return new ResourceNotFoundException("Work order not found");
    }

    private static String truncate(String text, int max) {
        return text == null ? null : text.length() > max ? text.substring(0, max) : text;
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static Instant notBefore(Instant candidate, Instant floor) {
        return floor != null && candidate.isBefore(floor) ? floor : candidate;
    }
}
