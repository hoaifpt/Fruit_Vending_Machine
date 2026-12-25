package com.fruitmachine.backend.maintenance.service;

import com.fruitmachine.backend.machine.service.FirmwareVersion;
import com.fruitmachine.backend.machine.service.Gates;
import com.fruitmachine.backend.maintenance.dto.MaintenanceLoadInput;
import com.fruitmachine.backend.maintenance.entity.MaintenanceCommandLoad;
import com.fruitmachine.backend.maintenance.repository.MaintenanceCommandLoadRepository;
import com.fruitmachine.backend.order.repository.OrderRepository;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.restock.service.RestockLoads;
import com.fruitmachine.backend.workorder.task.entity.WorkOrderTask;
import com.fruitmachine.backend.workorder.task.service.TaskScope;
import org.springframework.security.access.AccessDeniedException;
import com.fruitmachine.backend.order.service.ManualDeliveryService;
import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.notification.service.NotificationPublisher;
import com.fruitmachine.backend.notification.service.NotificationRequest;
import com.fruitmachine.backend.notification.enums.NotificationTargetType;
import com.fruitmachine.backend.notification.enums.NotificationType;
import com.fruitmachine.backend.workorder.service.ColumnOperationGuard;
import com.fruitmachine.backend.workorder.enums.WorkOrderStatus;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fruitmachine.backend.audit.entity.AuditLog;
import com.fruitmachine.backend.audit.repository.AuditLogRepository;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.config.properties.MaintenanceCommandProperties;
import com.fruitmachine.backend.dispense.enums.DispenseStatus;
import com.fruitmachine.backend.dispense.repository.DispenseCommandRepository;
import com.fruitmachine.backend.dispense.service.MachineCommandGateway;
import com.fruitmachine.backend.inventory.entity.InventoryItem;
import com.fruitmachine.backend.inventory.enums.InventoryStatus;
import com.fruitmachine.backend.inventory.repository.InventoryItemRepository;
import com.fruitmachine.backend.machine.entity.Machine;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.machine.enums.MachineConnectivity;
import com.fruitmachine.backend.machine.enums.MachineStatus;
import com.fruitmachine.backend.machine.repository.MachineCommandLockRepository;
import com.fruitmachine.backend.machine.repository.MachineRepository;
import com.fruitmachine.backend.machine.repository.MachineSlotRepository;
import com.fruitmachine.backend.machine.service.ConnectivityEvaluator;
import com.fruitmachine.backend.maintenance.dto.CreateMaintenanceCommandRequest;
import com.fruitmachine.backend.maintenance.dto.MaintenanceCommandPageResponse;
import com.fruitmachine.backend.maintenance.dto.MaintenanceCommandResponse;
import com.fruitmachine.backend.maintenance.dto.ReconcileMaintenanceCommandRequest;
import com.fruitmachine.backend.maintenance.dto.ResetMachineRequest;
import com.fruitmachine.backend.maintenance.entity.MaintenanceCommand;
import com.fruitmachine.backend.maintenance.enums.MaintenanceCommandStatus;
import com.fruitmachine.backend.maintenance.enums.MaintenanceOperation;
import com.fruitmachine.backend.maintenance.enums.MaintenanceReason;
import com.fruitmachine.backend.maintenance.enums.ReconciliationOutcome;
import com.fruitmachine.backend.maintenance.event.MaintenanceCommandRequestedEvent;
import com.fruitmachine.backend.maintenance.repository.MaintenanceCommandRepository;
import com.fruitmachine.backend.mqtt.contract.MachineErrorCode;
import com.fruitmachine.backend.mqtt.contract.MachineEventType;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.user.repository.UserRepository;
import jakarta.persistence.criteria.Predicate;
import jakarta.validation.Valid;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/**
 * Maintenance commands (issue #64): creation under locks, delivery, machine reports, timeouts and Staff reconciliation.
 *
 * <p>Lock order, everywhere: machine command advisory lock (shared with dispense, so dispense and maintenance never overlap),
 * Machine row, Slot row, MaintenanceCommand row, InventoryItem rows. Inventory changes only on COMPLETED or reconciliation DONE,
 * exactly once (status check under the command row lock). 409 messages start with a stable code, e.g. {@code MACHINE_OFFLINE: ...}.
 */
@Slf4j
@Service
@Validated
@RequiredArgsConstructor
@EnableConfigurationProperties(MaintenanceCommandProperties.class)
public class MaintenanceCommandService {
    public static final String MACHINE_NOT_IN_MAINTENANCE = "MACHINE_NOT_IN_MAINTENANCE";
    public static final String MACHINE_COMMAND_IN_PROGRESS = "MACHINE_COMMAND_IN_PROGRESS";
    public static final String MACHINE_OFFLINE = "MACHINE_OFFLINE";
    public static final String SLOT_HAS_RESERVED_ITEM = "SLOT_HAS_RESERVED_ITEM";
    public static final String SLOT_EMPTY = "SLOT_EMPTY";
    public static final String IDEMPOTENCY_KEY_REUSED = "IDEMPOTENCY_KEY_REUSED";
    public static final String NOT_RECONCILABLE = "NOT_RECONCILABLE";
    public static final String EFFECT_NOT_POSSIBLE = "EFFECT_NOT_POSSIBLE";
    public static final String AUDIT_RECONCILED = "MAINTENANCE_COMMAND_RECONCILED";
    public static final String WORK_ORDER_OTHER_MACHINE = "WORK_ORDER_OTHER_MACHINE";
    public static final String WORK_ORDER_NOT_IN_PROGRESS = "WORK_ORDER_NOT_IN_PROGRESS";
    /** Issue #118: REMOVE_ITEM became OPEN_LOWER, CLOSE_LOWER and FEED_ONE. */
    public static final String OPERATION_RETIRED = "OPERATION_RETIRED";
    /** Issue #118: the machine runs firmware older than 0.5.0 (or never reported one). */
    public static final String FIRMWARE_UNSUPPORTED = "FIRMWARE_UNSUPPORTED";
    public static final String REMOVED_COUNT_EXCEEDS_STOCK = "REMOVED_COUNT_EXCEEDS_STOCK";
    public static final String LOADS_NOT_POSSIBLE = "LOADS_NOT_POSSIBLE";
    /** Issues #91, #118: machine history event (source BACKEND) when BOOT reports gates other than the backend thought. */
    public static final String EVENT_GATES_AT_BOOT = "BACKEND_GATES_CHANGED_AT_BOOT";

    public static final String ACCEPT_TIMEOUT = "ACCEPT_TIMEOUT";
    public static final String COMPLETE_TIMEOUT = "COMPLETE_TIMEOUT";
    public static final String ACCEPTED_AFTER_TIMEOUT = "ACCEPTED_AFTER_TIMEOUT";
    public static final String MACHINE_LEFT_MAINTENANCE = "MACHINE_LEFT_MAINTENANCE";
    static final Pattern IDEMPOTENCY_KEY = Pattern.compile("^[A-Za-z0-9_-]{8,64}$");
    /** Issue #174: machine command id of step n (1-based) of a command, {@code <commandCode>-<n>}. */
    static final Pattern STEP_ID = Pattern.compile("^(MC-[0-9a-f]{32})-([1-9])$");
    static final String FAULT_STATE = "FAULT";
    private static final Set<MaintenanceCommandStatus> UNFINISHED = MaintenanceCommandStatus.UNFINISHED;
    private static final Set<MaintenanceCommandStatus> NOT_ACCEPTED = EnumSet.of(MaintenanceCommandStatus.PENDING, MaintenanceCommandStatus.SENT);
    private static final Set<DispenseStatus> DISPENSE_IN_FLIGHT = EnumSet.of(DispenseStatus.SENT, DispenseStatus.ACKNOWLEDGED);
    private static final Set<String> NOT_EXECUTED_INVALID = Set.of(MachineErrorCode.Reason.INVALID_COMMAND_ID.name(),
            MachineErrorCode.Reason.INVALID_COLUMN.name(), MachineErrorCode.Reason.UNSUPPORTED_SCHEMA.name());
    private static final int MAX_PAGE_SIZE = 100;

    public enum Outcome { APPLIED, DUPLICATE, IGNORED, UNKNOWN_COMMAND, WRONG_MACHINE }

    /** The created or the existing (same Idempotency-Key and body) command. */
    public record Created(MaintenanceCommandResponse command, boolean created) { }

    private final MaintenanceCommandRepository commands;
    private final MaintenanceEffectApplier effects;
    private final MachineRepository machines;
    private final MachineSlotRepository slots;
    private final InventoryItemRepository items;
    private final DispenseCommandRepository dispenseCommands;
    private final MachineCommandLockRepository machineLock;
    private final ConnectivityEvaluator connectivity;
    private final UserRepository users;
    private final com.fruitmachine.backend.audit.service.AuditWriter auditWriter;
    private final MachineCommandGateway gateway;
    private final ApplicationEventPublisher events;
    private final MaintenanceCommandProperties properties;
    private final Clock clock;
    private final jakarta.persistence.EntityManager entityManager;
    private final com.fruitmachine.backend.workorder.repository.WorkOrderRepository workOrders;
    private final ColumnOperationGuard columnGuard;
    private final TaskScope taskScope;
    private final com.fruitmachine.backend.machine.service.MachineEventRecorder machineEvents;
    private final NotificationPublisher publisher;
    private final ManualDeliveryService handOver;
    private final OrderRepository orders;
    private final RestockLoads restockLoads;
    private final MaintenanceCommandLoadRepository commandLoads;
    private final com.fruitmachine.backend.common.time.BusinessCalendar calendar;
    /** Last delivery attempt per unfinished command, so the dispatcher re-sends only after resend-interval (single instance). */
    private final Map<UUID, Instant> lastAttempt = new ConcurrentHashMap<>();

    // ---- creation ----

    @Transactional
    @PreAuthorize(Permissions.HAS_MAINTENANCE_COMMAND_EXECUTE)
    public Created create(UUID machineId, UUID slotId, String idempotencyKey, @Valid CreateMaintenanceCommandRequest request) {
        if (request.operation() == MaintenanceOperation.RESET) throw new BadRequestException("RESET is sent with POST /api/v1/machines/{machineId}/reset");
        if (request.operation() == MaintenanceOperation.REMOVE_ITEM)
            throw new BadRequestException(OPERATION_RETIRED + ": REMOVE_ITEM was replaced by OPEN_LOWER, CLOSE_LOWER and FEED_ONE");
        Integer removedCount = request.removedCount();
        MaintenanceReason reason = request.reason();
        if (request.removed() != null) {
            // Issue #124: the frontend sends {count, reason}; one form per request.
            if (request.operation() != MaintenanceOperation.CLOSE_LOWER || removedCount != null || reason != null || request.removed().count() == null)
                throw new BadRequestException("removed {count, reason} is used with CLOSE_LOWER instead of removedCount and reason",
                        Map.of("removed", "CLOSE_LOWER only, with count, and not together with removedCount / reason"));
            removedCount = request.removed().count();
            reason = request.removed().reason();
        }
        Wanted wanted = new Wanted(request.operation(), reason, request.note(), request.workOrderId(), request.taskId(),
                request.handedToCustomer() == null ? null : request.handedToCustomer().orderId(), removedCount, request.loads() == null ? List.of() : request.loads());
        wanted.validate();
        return createCommand(machineId, slotId, idempotencyKey, wanted);
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_MACHINE_RESET)
    public Created reset(UUID machineId, String idempotencyKey, @Valid ResetMachineRequest request) {
        return createCommand(machineId, null, idempotencyKey,
                new Wanted(MaintenanceOperation.RESET, null, request == null ? null : request.note(), null, null, null, null, List.of()));
    }

    /** What the caller asked for; the body rules that need no data. */
    private record Wanted(MaintenanceOperation operation, MaintenanceReason reason, String note, UUID workOrderId, UUID taskId, UUID handedToOrderId,
            Integer removedCount, List<MaintenanceLoadInput> loads) {
        void validate() {
            boolean closesLower = operation == MaintenanceOperation.CLOSE_LOWER || operation == MaintenanceOperation.CLOSE_ALL;
            if (handedToOrderId != null && operation != MaintenanceOperation.CLOSE_LOWER) throw new BadRequestException("handedToCustomer is only used with CLOSE_LOWER");
            if (!loads.isEmpty() && operation != MaintenanceOperation.CLOSE_UPPER) throw new BadRequestException("loads is only used with CLOSE_UPPER");
            if (removedCount != null && !closesLower) throw new BadRequestException("removedCount is only used with CLOSE_LOWER and CLOSE_ALL");
            if (removedCount != null && handedToOrderId != null) throw new BadRequestException("send removedCount or handedToCustomer, not both");
            if (operation == MaintenanceOperation.CLOSE_LOWER && removedCount != null && removedCount > 1)
                throw new BadRequestException("removedCount must be 0 or 1 with CLOSE_LOWER; use OPEN_ALL and CLOSE_ALL for more bowls");
            if (reason != null && (removedCount == null || removedCount == 0)) throw new BadRequestException("reason is only used when bowls are removed");
            TaskScope.requireNote(reason, note);
        }

        /** The retry of a command; what the backend chose itself (reason, task, batch) may be left out. */
        boolean matches(MaintenanceCommand command) {
            return command.getOperation() == operation && (reason == null || reason == command.getReason()) && Objects.equals(note, command.getNote())
                    && Objects.equals(workOrderId, command.getWorkOrderId()) && (taskId == null || taskId.equals(command.getTaskId()))
                    && Objects.equals(handedToOrderId, command.getHandedToOrderId()) && sameCount(command) && sameLoads(command.getLoads());
        }

        private boolean sameCount(MaintenanceCommand command) {
            if (handedToOrderId != null) return true;
            Integer stored = command.getRemovedCount();
            // Limited to the stock when it took effect.
            return Objects.equals(removedCount, stored) || (command.isCountMismatch() && removedCount != null && stored != null && removedCount > stored);
        }

        private boolean sameLoads(List<MaintenanceCommandLoad> stored) {
            if (stored.size() != loads.size()) return false;
            for (int i = 0; i < loads.size(); i++) {
                MaintenanceLoadInput load = loads.get(i);
                MaintenanceCommandLoad saved = stored.get(i);
                if (!load.lineId().equals(saved.getRestockLineId()) || load.quantity() != saved.getQuantity()
                        || (load.batchId() != null && !load.batchId().equals(saved.getBatchId()))) return false;
            }
            return true;
        }
    }

    private Created createCommand(UUID machineId, UUID slotId, String idempotencyKey, Wanted wanted) {
        MaintenanceOperation operation = wanted.operation();
        if (idempotencyKey == null || !IDEMPOTENCY_KEY.matcher(idempotencyKey).matches())
            throw new BadRequestException("Idempotency-Key header is required: 8 to 64 characters of A-Z, a-z, 0-9, _ or -");
        User actor = actor();
        machineLock.acquire(machineId);
        var existing = commands.findByRequestedByIdAndIdempotencyKey(actor.getId(), idempotencyKey);
        if (existing.isPresent()) {
            MaintenanceCommand command = existing.get();
            if (!command.getMachineId().equals(machineId) || !Objects.equals(command.getSlotId(), slotId) || !wanted.matches(command))
                throw conflict(IDEMPOTENCY_KEY_REUSED, "this Idempotency-Key was already used for a different command");
            return new Created(response(commands.findDetailsById(command.getId()).orElseThrow()), false);
        }
        Machine machine = machines.findForUpdateById(machineId).orElseThrow(() -> new ResourceNotFoundException("Machine not found"));
        MachineSlot slot = slotId == null ? null
                : slots.findForUpdateByIdAndMachineId(slotId, machineId).orElseThrow(() -> new ResourceNotFoundException("Slot not found in specified machine"));
        // Issue #89, #104: a column operation needs an IN_PROGRESS work order of this machine; assignee or manager (RESET: no work order).
        var workOrder = operation == MaintenanceOperation.RESET ? null : columnGuard.require(wanted.workOrderId(), machineId, actor.getId());
        if (machine.getStatus() != MachineStatus.MAINTENANCE)
            throw conflict(MACHINE_NOT_IN_MAINTENANCE, "maintenance commands need the machine in MAINTENANCE (sales stopped)");
        if (commands.existsByMachineIdAndStatusIn(machineId, UNFINISHED))
            throw conflict(MACHINE_COMMAND_IN_PROGRESS, "another maintenance command of this machine is not finished");
        if (dispenseCommands.existsByMachineIdAndStatusIn(machineId, DISPENSE_IN_FLIGHT))
            throw conflict(MACHINE_COMMAND_IN_PROGRESS, "a dispense command of this machine is running");
        if (connectivity.evaluate(machine) != MachineConnectivity.ONLINE)
            throw conflict(MACHINE_OFFLINE, "the machine is not online");

        MaintenanceCommand parent = null;
        UUID task = null;
        MaintenanceReason reason = null;
        List<MaintenanceCommandLoad> loads = List.of();
        if (slot != null) {
            if (operation.needsColumnControls() && !FirmwareVersion.hasColumnControls(machine.getFirmwareVersion()))
                throw conflict(FIRMWARE_UNSUPPORTED, operation + " needs firmware 0.5.0 or newer; the machine reports "
                        + (machine.getFirmwareVersion() == null ? "no version" : machine.getFirmwareVersion()));
            if (!operation.closes()) requireMayOpen(slot, operation);
            else parent = openToClose(slot.getId(), operation);

            // Issues #93, #118: an opening belongs to an OPEN task (or restock line) of this work order on this slot; closing is always
            // allowed. Work orders started before tasks existed may do everything and name the reason themselves.
            boolean legacy = workOrder.isLegacyColumnScope();
            if (legacy && wanted.taskId() != null) throw new BadRequestException("taskId is not used by a work order started before tasks existed");
            WorkOrderTask used = legacy ? null : taskScope.forCommand(workOrder, slot, operation, parent == null ? null : parent.getTaskId(), wanted.taskId());
            task = used == null ? null : used.getId();
            // Issue #125: the bowls of a column with a result task are counted once, through the result. Issue #172: the jammed bowl is still
            // put back (0) or discarded (1, DISPENSE_FAILED) with CLOSE_LOWER or CLOSE_ALL while the work order has its REMOVE_JAMMED task open.
            boolean jamClose = (operation == MaintenanceOperation.CLOSE_LOWER || operation == MaintenanceOperation.CLOSE_ALL) && wanted.removedCount() != null
                    && (wanted.removedCount() == 0 || (wanted.removedCount() == 1 && wanted.reason() == MaintenanceReason.DISPENSE_FAILED))
                    && items.countBySlotIdAndStatusIn(slot.getId(), Set.of(InventoryStatus.DISPENSE_FAILED)) > 0
                    && !legacy && taskScope.hasOpenJam(workOrder, slot);
            if (!legacy && (wanted.removedCount() != null || !wanted.loads().isEmpty()) && !jamClose && taskScope.awaitsResult(workOrder, slot))
                throw conflict(TaskScope.USE_TASK_RESULT, "column " + slot.getSlotCode() + " has a task finished through its result: close the gate without counts "
                        + "and enter the bowls with POST /work-orders/" + workOrder.getId() + "/tasks/{taskId}/result");
            if (wanted.handedToOrderId() != null) {
                requireHandOver(wanted.handedToOrderId(), slot.getId());
                reason = MaintenanceReason.DISPENSE_FAILED;
            } else if (wanted.removedCount() != null && wanted.removedCount() > 0) {
                long stock = items.countBySlotIdAndStatusIn(slot.getId(), MaintenanceEffectApplier.REMOVABLE);
                if (wanted.removedCount() > stock)
                    throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.REMOVED_COUNT_EXCEEDS_STOCK,
                            Map.of("slotCode", slot.getSlotCode(), "stock", stock),
                            REMOVED_COUNT_EXCEEDS_STOCK + ": column " + slot.getSlotCode() + " holds " + stock + " bowl(s) that can be taken out");
                if (legacy && wanted.reason() == null) throw new BadRequestException("reason is required for a work order started before tasks existed");
                reason = wanted.reason() != null ? wanted.reason() : TaskScope.defaultReason(workOrder, used);
            } else if (!wanted.loads().isEmpty()) {
                if (!holds(Permissions.RESTOCK_EXECUTE)) throw new AccessDeniedException("RESTOCK_EXECUTE is needed to load bowls");
                loads = restockLoads.check(workOrder, slot, wanted.loads(), now());
            }
        }

        var command = new MaintenanceCommand();
        command.setCommandCode(newCode());
        command.setMachineId(machineId);
        command.setSlotId(slotId);
        command.setOperation(operation);
        command.setReason(reason);
        command.setNote(wanted.note());
        command.setRequestedBy(actor);
        command.setIdempotencyKey(idempotencyKey);
        command.setWorkOrderId(wanted.workOrderId());
        command.setParentCommandId(parent == null ? null : parent.getId());
        command.setTaskId(task);
        command.setHandedToOrderId(wanted.handedToOrderId());
        command.setRemovedCount(wanted.handedToOrderId() == null ? wanted.removedCount() : Integer.valueOf(1));
        commands.saveAndFlush(command);
        loads.forEach(load -> load.setCommandId(command.getId()));
        commandLoads.saveAllAndFlush(loads);
        // The read-only associations (machine, slot, loads and their batches) of new entities are only populated by a reload.
        loads.forEach(entityManager::refresh);
        entityManager.refresh(command);
        events.publishEvent(new MaintenanceCommandRequestedEvent(command.getId()));
        changed(command);
        log.info("Maintenance command {} {} created for machine {} by {}", command.getCommandCode(), operation, machine.getCode(), actor.getEmail());
        return new Created(response(commands.findDetailsById(command.getId()).orElseThrow()), true);
    }

    /**
     * Issue #89: the assignee of the command's work order reconciles it, while that work order is IN_PROGRESS. Issue #132: another user who can
     * see the work order gets 403 NOT_ASSIGNEE (reassign to take over), one who cannot gets 404. A command without work order (legacy) or whose work order ended (DONE, CANCELLED) follows the legacy rule:
     * any MAINTENANCE_COMMAND_EXECUTE holder.
     */
    private void requireReconciler(MaintenanceCommand command, User actor) {
        if (command.getWorkOrderId() == null) return;
        var order = workOrders.findById(command.getWorkOrderId()).orElse(null);
        if (order == null || order.getStatus() == WorkOrderStatus.DONE || order.getStatus() == WorkOrderStatus.CANCELLED) return;
        com.fruitmachine.backend.workorder.service.WorkOrderAccess.requireAssignee(order, actor.getId(),
                () -> new ResourceNotFoundException("Maintenance command not found"));
        if (order.getStatus() != WorkOrderStatus.IN_PROGRESS)
            throw conflict(WORK_ORDER_NOT_IN_PROGRESS, "the work order is " + order.getStatus() + "; reconcile while it is IN_PROGRESS");
    }

    /**
     * What an opening or FEED_ONE needs of the column. Issue #168 (SENSOR-1): each column has its own drop switch, so other columns' open gates
     * do not matter (GATES_OPEN is no longer returned here).
     */
    private void requireMayOpen(MachineSlot slot, MaintenanceOperation operation) {
        if (items.countBySlotIdAndStatusIn(slot.getId(), Set.of(InventoryStatus.RESERVED)) > 0)
            throw conflict(SLOT_HAS_RESERVED_ITEM, "a bowl of this column is reserved for an order");
        boolean blocked = operation == MaintenanceOperation.FEED_ONE ? slot.anyGateOpen()
                : (operation.lower() && slot.isLowerOpen()) || (operation.upper() && slot.isUpperOpen());
        if (blocked) throw conflict(Gates.GATE_ALREADY_OPEN, operation + " needs the gates it moves closed; open now: column " + slot.describeGates());
        if (operation == MaintenanceOperation.FEED_ONE && items.countBySlotIdAndStatusIn(slot.getId(), MaintenanceEffectApplier.PHYSICAL) == 0)
            throw conflict(SLOT_EMPTY, "the column holds no bowl");
    }

    /** The latest open the machine accepted that moved a gate of this close, unless a close finished it already; null: reported at BOOT, or closed. */
    private MaintenanceCommand openToClose(UUID slotId, MaintenanceOperation close) {
        var opens = MaintenanceEffectApplier.OPENS.stream().filter(o -> (o.lower() && close.lower()) || (o.upper() && close.upper())).toList();
        MaintenanceCommand last = commands.findAccepted(slotId, opens, PageRequest.of(0, 1)).stream().findFirst().orElse(null);
        if (last == null) return null;
        var closed = commands.findClosesAfter(last.getId(), MaintenanceEffectApplier.CLOSES);
        boolean lowerLeft = last.getOperation().lower() && close.lower() && closed.stream().noneMatch(MaintenanceOperation::lower);
        boolean upperLeft = last.getOperation().upper() && close.upper() && closed.stream().noneMatch(MaintenanceOperation::upper);
        return lowerLeft || upperLeft ? last : null;
    }

    /** Issue #116: checked again when the bowl is out. */
    private void requireHandOver(UUID orderId, UUID slotId) {
        InventoryItem bowl = orders.findById(orderId).flatMap(order -> effects.jammedBowl(slotId, order, false))
                .orElseThrow(() -> ManualDeliveryService.notAllowed("no jammed bowl of this column was reserved for that paid, DISPENSE_FAILED, not refunded order"));
        handOver.requireAllowed(orderId, bowl, now());
    }

    private static boolean holds(String permission) {
        return SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream().anyMatch(a -> permission.equals(a.getAuthority()));
    }

    // ---- delivery and timeouts ----

    /**
     * First delivery right after the creating transaction committed, and (issue #174) each next step once the machine completed the previous
     * one; skipped when the machine is busy or the step is not due yet (the dispatcher retries).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void send(UUID commandId) {
        UUID machineId = commands.findMachineIdById(commandId).orElse(null);
        if (machineId == null || !machineLock.tryAcquire(machineId)) return;
        Machine machine = machines.findForShareById(machineId).orElseThrow();
        MaintenanceCommand command = commands.findForUpdateById(commandId).orElseThrow();
        Instant now = now();
        if (NOT_ACCEPTED.contains(command.getStatus()) || currentStepDue(command, now)) publish(command, machine, now);
    }

    /**
     * An accepted command whose current step is due (issue #174: a later one may wait) and not COMPLETED yet. The first step counts too: its
     * COMPLETED can be lost on the way (the firmware publishes QoS 0), and asking again is what ends the wait before the complete timeout.
     */
    private static boolean currentStepDue(MaintenanceCommand command, Instant now) {
        return command.getStatus() == MaintenanceCommandStatus.ACCEPTED && !command.getOperation().steps().isEmpty()
                && (command.getStepDueAt() == null || !command.getStepDueAt().isAfter(now));
    }

    @Transactional(readOnly = true)
    public List<UUID> openCommandIds(int limit) {
        return commands.findIdsByStatusIn(UNFINISHED, PageRequest.of(0, limit));
    }

    /** Dispatcher step for one unfinished command: time it out, or (re-)publish it when due. */
    @Transactional
    public void expireOrResend(UUID commandId) {
        UUID machineId = commands.findMachineIdById(commandId).orElse(null);
        if (machineId == null) return;
        machineLock.acquire(machineId);
        Machine machine = machines.findForShareById(machineId).orElseThrow();
        MaintenanceCommand command = commands.findForUpdateById(commandId).orElseThrow();
        Instant now = now();
        switch (command.getStatus()) {
            case PENDING, SENT -> {
                if (!command.getCreatedAt().plus(properties.acceptTimeout()).isAfter(now)) {
                    finish(command, MaintenanceCommandStatus.FAILED, ACCEPT_TIMEOUT, now);
                    log.warn("Maintenance command {} was not accepted within {}: FAILED", command.getCommandCode(), properties.acceptTimeout());
                    return;
                }
                Instant last = lastAttempt.get(commandId);
                if (last == null || !last.plus(properties.resendInterval()).isAfter(now)) publish(command, machine, now);
            }
            case ACCEPTED -> {
                if (!command.getAcceptedAt().plus(properties.completeTimeout()).isAfter(now)) {
                    finish(command, MaintenanceCommandStatus.NEEDS_RECONCILIATION, COMPLETE_TIMEOUT, now);
                    log.warn("Maintenance command {} accepted but not completed within {}: needs reconciliation", command.getCommandCode(),
                            properties.completeTimeout());
                    return;
                }
                // The current step is re-sent until the machine reports it COMPLETED; the firmware answers a repeated step id with ACCEPTED
                // (still running) or its remembered result, and moves nothing.
                Instant last = lastAttempt.get(commandId);
                if (currentStepDue(command, now) && (last == null || !last.plus(properties.resendInterval()).isAfter(now))) publish(command, machine, now);
            }
            default -> lastAttempt.remove(commandId);
        }
    }

    /** Caller holds the machine command lock. A command that cannot be delivered now is retried by the dispatcher. */
    private void publish(MaintenanceCommand command, Machine machine, Instant now) {
        if (machine.getStatus() != MachineStatus.MAINTENANCE) {
            log.debug("Maintenance command {} waits: machine {} is {}", command.getCommandCode(), machine.getCode(), machine.getStatus());
            return;
        }
        if (dispenseCommands.existsByMachineIdAndStatusIn(machine.getId(), DISPENSE_IN_FLIGHT)) return;
        lastAttempt.put(command.getId(), now);
        var steps = command.getOperation().steps();
        boolean delivered;
        if (command.getOperation() == MaintenanceOperation.RESET) {
            delivered = gateway.sendReset(machine.getCode(), command.getCommandCode());
        } else if (steps.isEmpty()) {
            // REMOVE_ITEM (history): sent as it was before issue #118.
            delivered = gateway.sendMaintenance(machine.getCode(), command.getOperation().commandType(), command.getCommandCode(),
                    command.getSlot().getSlotCode());
        } else {
            // Issue #174: one servo per machine command, OPEN_/CLOSE_ LOWER / UPPER.
            int index = command.getStepIndex();
            var step = steps.get(index);
            delivered = gateway.sendMaintenance(machine.getCode(), step.commandType(), MaintenanceOperation.Step.commandId(command.getCommandCode(), index),
                    command.getSlot().getSlotCode());
        }
        if (!delivered) return;
        command.setAttemptCount(command.getAttemptCount() + 1);
        if (command.getStatus() == MaintenanceCommandStatus.PENDING) {
            command.setStatus(MaintenanceCommandStatus.SENT);
            command.setSentAt(notBefore(now, command.getCreatedAt()));
            changed(command);
        }
        commands.flush();
    }

    // ---- machine reports ----

    /** Applies a machine report; unknown codes, other machines, wrong prefixes and repeats change nothing. Never throws for bad input. */
    @Transactional
    public Outcome handleMachineEvent(String machineCode, MaintenanceReport report) {
        if (report.commandCode() == null) return Outcome.UNKNOWN_COMMAND;
        // Issue #174: a step of a gate operation reports <commandCode>-<n>.
        var stepId = STEP_ID.matcher(report.commandCode());
        boolean stepped = stepId.matches();
        String code = stepped ? stepId.group(1) : report.commandCode();
        int step = stepped ? Integer.parseInt(stepId.group(2)) - 1 : 0;
        var route = commands.findRouteByCommandCode(code).orElse(null);
        if (route == null) return Outcome.UNKNOWN_COMMAND;
        if (!route.getMachineCode().equals(machineCode)) {
            log.warn("Machine {} reported {} for maintenance command {} of another machine; ignored", machineCode, report.eventType(), report.commandCode());
            return Outcome.WRONG_MACHINE;
        }
        var steps = route.getOperation().steps();
        if (stepped != !steps.isEmpty() || step >= Math.max(1, steps.size())) {
            log.warn("Machine {} reported {} for {} as {}; ignored", machineCode, report.eventType(), route.getOperation(), report.commandCode());
            return Outcome.IGNORED;
        }
        String type = steps.isEmpty() ? route.getOperation().commandType() : steps.get(step).commandType();
        String prefix = type + "_";
        if (report.eventType() == null || !report.eventType().startsWith(prefix)) {
            log.warn("Machine {} reported {} for {} command {}; ignored", machineCode, report.eventType(), route.getOperation(), report.commandCode());
            return Outcome.IGNORED;
        }
        String phase = report.eventType().substring(prefix.length());
        if (!MachineEventType.LIFECYCLE.get(type).contains(phase)) return Outcome.IGNORED;
        machineLock.acquire(route.getMachineId());
        MaintenanceCommand command = commands.findForUpdateById(route.getId()).orElseThrow();
        Instant now = now();
        if (stepped && step != command.getStepIndex()) {
            // An earlier step said again (a re-send answered twice), or a step the backend did not send yet.
            boolean repeat = step < command.getStepIndex() && (MachineEventType.ACCEPTED.equals(phase) || MachineEventType.COMPLETED.equals(phase));
            return repeat ? Outcome.DUPLICATE : Outcome.IGNORED;
        }
        boolean lastStep = step == steps.size() - 1 || steps.isEmpty();
        Outcome outcome = switch (phase) {
            case MachineEventType.ACCEPTED -> accepted(command, now);
            case MachineEventType.COMPLETED -> lastStep ? completed(command, report, now) : stepCompleted(command, now);
            case MachineEventType.ABORTED -> aborted(command, report, now);
            default -> rejected(command, report, now);
        };
        commands.flush();
        return outcome;
    }

    private Outcome accepted(MaintenanceCommand command, Instant now) {
        switch (command.getStatus()) {
            case PENDING, SENT -> {
                if (command.getSentAt() == null) command.setSentAt(notBefore(now, command.getCreatedAt()));
                command.setAcceptedAt(notBefore(now, command.getSentAt()));
                // RESET has no cycle: accepting it is its result; FAULT_CLEARED (alerts) follows.
                if (command.getOperation() == MaintenanceOperation.RESET) finish(command, MaintenanceCommandStatus.COMPLETED, null, now);
                else command.setStatus(MaintenanceCommandStatus.ACCEPTED);
                changed(command);
                return Outcome.APPLIED;
            }
            case FAILED -> {
                if (!ACCEPT_TIMEOUT.equals(command.getFailureReason()) || command.getOperation() == MaintenanceOperation.RESET) return Outcome.IGNORED;
                // Given up too early: the machine may be moving now, so Staff has to check what happened.
                command.setAcceptedAt(notBefore(now, command.getSentAt() == null ? command.getCreatedAt() : command.getSentAt()));
                command.setStatus(MaintenanceCommandStatus.NEEDS_RECONCILIATION);
                command.setFailureReason(ACCEPTED_AFTER_TIMEOUT);
                changed(command);
                log.warn("Maintenance command {} accepted after its timeout: needs reconciliation", command.getCommandCode());
                return Outcome.APPLIED;
            }
            default -> {
                return Outcome.DUPLICATE;
            }
        }
    }

    /**
     * Issue #174: a step before the last one is done; the next one is sent at once (or after FEED_ONE's feed-hold). Only an unfinished command
     * goes on: a step completed after the command failed or timed out leaves it to the Staff (the gates are checked there).
     */
    private Outcome stepCompleted(MaintenanceCommand command, Instant now) {
        if (!command.getStatus().unfinished()) return Outcome.IGNORED;
        if (command.getSentAt() == null) command.setSentAt(notBefore(now, command.getCreatedAt()));
        if (command.getAcceptedAt() == null) command.setAcceptedAt(notBefore(now, command.getSentAt()));
        command.setStatus(MaintenanceCommandStatus.ACCEPTED);
        int next = command.getStepIndex() + 1;
        command.setStepIndex((short) next);
        command.setStepDueAt(command.getOperation().steps().get(next).holdBefore() ? now.plus(properties.feedHold()) : now);
        lastAttempt.remove(command.getId());
        commands.flush();
        changed(command);
        events.publishEvent(new com.fruitmachine.backend.maintenance.event.MaintenanceStepReadyEvent(command.getId(), command.getStepDueAt()));
        return Outcome.APPLIED;
    }

    /** The machine is the witness of the physical action: applied once, also late (after FAILED or NEEDS_RECONCILIATION). */
    private Outcome completed(MaintenanceCommand command, MaintenanceReport report, Instant now) {
        if (command.getStatus() == MaintenanceCommandStatus.COMPLETED || command.getStatus() == MaintenanceCommandStatus.RECONCILED) return Outcome.DUPLICATE;
        if (command.getOperation() == MaintenanceOperation.REMOVE_ITEM) {
            // Sent and given up before issue #118: its effect no longer exists; the stock is corrected by hand.
            log.warn("Machine reported retired command {} as completed; nothing changed", command.getCommandCode());
            return Outcome.IGNORED;
        }
        if (command.getOperation().closes() && command.getOperation().lower()) command.setBowlCount(report.bowlCount());
        if (command.getSentAt() == null) command.setSentAt(notBefore(now, command.getCreatedAt()));
        if (command.getAcceptedAt() == null) command.setAcceptedAt(notBefore(now, command.getSentAt()));
        var effect = effects.apply(command, now);
        if (effect.result() == MaintenanceEffectApplier.Result.SUPERSEDED) {
            log.warn("Maintenance command {} completed after a later close of the same gate was booked; nothing changed", command.getCommandCode());
            return Outcome.IGNORED;
        }
        if (effect.result() != MaintenanceEffectApplier.Result.APPLIED) {
            // Nothing was booked, e.g. the order was refunded or the batch taken off sale while the command ran. What happened is for the Staff to say.
            boolean handedOver = effect.result() == MaintenanceEffectApplier.Result.HAND_OVER_REFUSED;
            finish(command, MaintenanceCommandStatus.NEEDS_RECONCILIATION, handedOver ? ManualDeliveryService.HAND_OVER_NOT_ALLOWED : LOADS_NOT_POSSIBLE, now);
            log.warn("Maintenance command {} completed but could not be booked ({}): needs reconciliation", command.getCommandCode(), effect.why());
            return Outcome.APPLIED;
        }
        finish(command, MaintenanceCommandStatus.COMPLETED, null, now);
        return Outcome.APPLIED;
    }

    private Outcome aborted(MaintenanceCommand command, MaintenanceReport report, Instant now) {
        if (!command.getStatus().unfinished()) return Outcome.IGNORED;
        String reason = report.reason() == null ? "ABORTED" : "ABORTED_" + report.reason();
        finish(command, MaintenanceCommandStatus.NEEDS_RECONCILIATION, reason.length() > 48 ? reason.substring(0, 48) : reason, now);
        log.warn("Maintenance command {} aborted ({}): needs reconciliation", command.getCommandCode(), reason);
        return Outcome.APPLIED;
    }

    /**
     * BUSY or a busy controller state: the command stays SENT and is re-sent. CONTROLLER_FAULT or the FAULT state: FAILED.
     * COLUMN_OPEN / GATE_OPEN: FAILED, not re-sent. INVALID_* / UNSUPPORTED_SCHEMA: FAILED and an ERROR (a backend bug). A rejection after ACCEPTED contradicts the machine's own
     * report: Staff checks.
     */
    private Outcome rejected(MaintenanceCommand command, MaintenanceReport report, Instant now) {
        if (!command.getStatus().unfinished()) return Outcome.IGNORED;
        String reason = report.reason();
        boolean fault = MachineErrorCode.Reason.CONTROLLER_FAULT.name().equals(reason) || (reason == null && FAULT_STATE.equals(report.state()));
        boolean invalid = reason != null && NOT_EXECUTED_INVALID.contains(reason);
        // Issues #91, #120: the firmware has a gate open and refuses the command; not a backend bug, never re-sent.
        boolean columnOpen = MachineErrorCode.Reason.COLUMN_OPEN.name().equals(reason) || MachineErrorCode.Reason.GATE_OPEN.name().equals(reason);
        if (!fault && !invalid && !columnOpen) return Outcome.IGNORED;
        if (command.getStatus() == MaintenanceCommandStatus.ACCEPTED) {
            finish(command, MaintenanceCommandStatus.NEEDS_RECONCILIATION, fault ? MachineErrorCode.Reason.CONTROLLER_FAULT.name() : reason, now);
            return Outcome.APPLIED;
        }
        finish(command, MaintenanceCommandStatus.FAILED, fault ? MachineErrorCode.Reason.CONTROLLER_FAULT.name() : reason, now);
        if (columnOpen) log.warn("Machine {} rejected maintenance command {}: a gate is open on the machine", command.getMachineId(), command.getCommandCode());
        if (invalid) log.error("Machine {} rejected maintenance command {} as {}: the backend sent a command this firmware cannot run",
                command.getMachineId(), command.getCommandCode(), reason);
        return Outcome.APPLIED;
    }

    /** Issue #185: open screens reload the command. */
    private void changed(MaintenanceCommand command) {
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.MAINTENANCE_COMMAND, command.getId(), command.getMachineId()));
    }

    private void finish(MaintenanceCommand command, MaintenanceCommandStatus status, String failureReason, Instant now) {
        command.setStatus(status);
        command.setFailureReason(failureReason);
        command.setFinishedAt(notBefore(now, command.getCreatedAt()));
        lastAttempt.remove(command.getId());
        commands.flush();
        changed(command);
        if (status == MaintenanceCommandStatus.NEEDS_RECONCILIATION || status == MaintenanceCommandStatus.FAILED) announce(command, status, failureReason);
    }

    /**
     * Issue #106: the requester is told that their command needs reconciliation (unknown result) or failed (refused, no answer), once per
     * command and status. It opens the command's work order; a command without one (RESET) opens the machine.
     */
    private void announce(MaintenanceCommand command, MaintenanceCommandStatus status, String reason) {
        String column = command.getSlot() == null ? "" : " cột " + command.getSlot().getSlotCode();
        boolean unknown = status == MaintenanceCommandStatus.NEEDS_RECONCILIATION;
        var request = NotificationRequest.of(NotificationType.COMMAND_ATTENTION,
                        "Lệnh " + command.getOperation() + column + " máy " + command.getMachine().getCode() + (unknown ? " cần đối soát" : " không thực hiện được"),
                        (unknown ? "Không rõ máy đã làm xong chưa: kiểm tra tại máy rồi xác nhận kết quả." : "Máy không thực hiện lệnh: kiểm tra rồi gửi lại.")
                                + (reason == null ? "" : " Lý do: " + reason + "."))
                .to(command.getRequestedBy().getId()).severity(AlertSeverity.WARNING).workOrder(command.getWorkOrderId())
                .dedupe("COMMAND_ATTENTION:" + command.getId() + ":" + status);
        if (command.getWorkOrderId() == null) request.target(NotificationTargetType.MACHINE, command.getMachineId());
        else request.target(NotificationTargetType.MAINTENANCE_COMMAND, command.getId());
        publisher.publish(request);
    }

    // ---- reconciliation ----

    @Transactional
    @PreAuthorize(Permissions.HAS_MAINTENANCE_COMMAND_EXECUTE)
    public MaintenanceCommandResponse reconcile(UUID id, @Valid ReconcileMaintenanceCommandRequest request) {
        UUID machineId = commands.findMachineIdById(id).orElseThrow(() -> new ResourceNotFoundException("Maintenance command not found"));
        User actor = actor();
        machineLock.acquire(machineId);
        MaintenanceCommand command = commands.findForUpdateById(id).orElseThrow();
        requireReconciler(command, actor);
        if (command.getStatus() != MaintenanceCommandStatus.NEEDS_RECONCILIATION || command.getOperation() == MaintenanceOperation.RESET)
            throw conflict(NOT_RECONCILABLE, "only a NEEDS_RECONCILIATION command can be reconciled (status " + command.getStatus() + ")");
        Instant now = now();
        String before = command.getStatus().name();
        if (request.outcome() == ReconciliationOutcome.DONE) {
            var effect = effects.apply(command, now);
            if (effect.result() == MaintenanceEffectApplier.Result.HAND_OVER_REFUSED)
                throw ManualDeliveryService.notAllowed("the order can no longer be delivered by hand; reconcile NOT_DONE and close the gate again with removedCount");
            if (effect.result() == MaintenanceEffectApplier.Result.SUPERSEDED)
                throw conflict(EFFECT_NOT_POSSIBLE, "the gate was closed again and that close was booked; reconcile this one NOT_DONE");
            if (effect.result() == MaintenanceEffectApplier.Result.LOADS_REFUSED)
                throw conflict(EFFECT_NOT_POSSIBLE, "the loads cannot be booked (" + effect.why() + "); reconcile NOT_DONE and close the gate again with what is in the column");
        }
        command.setStatus(MaintenanceCommandStatus.RECONCILED);
        command.setReconciliationOutcome(request.outcome());
        command.setReconciledBy(actor);
        command.setReconciledAt(notBefore(now, command.getCreatedAt()));
        commands.flush();
        changed(command);

        auditWriter.writeAs(actor, AUDIT_RECONCILED, "MaintenanceCommand", command.getId(), JsonNodeFactory.instance.objectNode().put("status", before).put("failureReason", command.getFailureReason()), JsonNodeFactory.instance.objectNode().put("status", MaintenanceCommandStatus.RECONCILED.name())
                .put("outcome", request.outcome().name()).put("note", request.note())
                .put("removedCount", command.getRemovedCount() == null ? null : command.getRemovedCount()), false);
        return response(commands.findDetailsById(id).orElseThrow());
    }

    // ---- issues #91, #118: open gates ----

    /**
     * The gates the machine reports at BOOT, by slot code. {@code complete} (openGates, firmware 0.5.0): the flags follow the machine both ways.
     * Otherwise (openColumns of older firmware) a listed column is marked open and nothing is closed. Stock and head_ready do not change; a
     * difference is logged and kept in the machine history.
     */
    @Transactional
    public void onBootGates(UUID machineId, String machineCode, Set<String> lower, Set<String> upper, boolean complete, Instant now) {
        machineLock.acquire(machineId);
        for (MachineSlot slot : slots.findAllForUpdateByMachineId(machineId)) {
            boolean lowerNow = lower.contains(slot.getSlotCode()) || (!complete && slot.isLowerOpen());
            boolean upperNow = upper.contains(slot.getSlotCode()) || (!complete && slot.isUpperOpen());
            if (lowerNow == slot.isLowerOpen() && upperNow == slot.isUpperOpen()) continue;
            String before = slot.describeGates();
            slot.setGates(lowerNow, upperNow, now);
            slots.flush();
            events.publishEvent(DataChangedEvent.of(RealtimeTopic.MACHINE, machineId, machineId));
            log.warn("Machine {} reported other gates at BOOT: column {} was {} here", machineCode, slot.describeGates(), before);
            machineEvents.recordBackendEvent(machineId, EVENT_GATES_AT_BOOT, JsonNodeFactory.instance.objectNode().put("slotCode", slot.getSlotCode())
                    .put("slotId", slot.getId().toString()).put("before", before).put("after", slot.describeGates())
                    .put("lowerOpen", lowerNow).put("upperOpen", upperNow), now);
        }
    }

    /**
     * Health check: gates open for longer than {@code column-open-reminder-after} are reminded once per opening, to the assignee of the work
     * order that opened them and to the work order managers. Nothing is closed automatically. Runs in the caller's transaction.
     *
     * @return reminders sent (columns)
     */
    @Transactional
    public int remindOpenGates(UUID machineId, Instant now) {
        int sent = 0;
        for (UUID slotId : slots.findGateReminderDue(machineId, now.minus(properties.columnOpenReminderAfter()))) {
            MachineSlot slot = slots.findForUpdateById(slotId).orElse(null);
            if (slot == null || !slot.anyGateOpen() || slot.getGatesOpenRemindedAt() != null) continue;
            slot.setGatesOpenRemindedAt(now);
            slots.flush();
            var opened = commands.findAccepted(slotId, MaintenanceEffectApplier.OPENS, PageRequest.of(0, 1)).stream().findFirst().orElse(null);
            var order = opened == null || opened.getWorkOrderId() == null ? null : workOrders.findById(opened.getWorkOrderId()).orElse(null);
            String machineCode = slot.getMachine().getCode();
            String gates = slot.isLowerOpen() && slot.isUpperOpen() ? "Cửa dưới và cửa trên" : slot.isLowerOpen() ? "Cửa dưới" : "Cửa trên";
            String title = gates + " cột " + slot.getSlotCode() + " máy " + machineCode + " đang mở quá lâu";
            String message = gates + " của cột " + slot.getSlotCode() + " máy " + machineCode + " đã mở từ "
                    + java.time.format.DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy").withZone(calendar.zone()).format(slot.getGatesOpenedAt())
                    + ". Làm xong thì đóng cửa và nhập số hộp đã lấy hoặc đã nạp" + (order == null ? "." : " trong công việc " + order.getCode() + ".");
            // Issue #106: the assignee of the work order and the managers, once per opening, after the health check committed.
            publisher.publish(NotificationRequest.of(NotificationType.COLUMN_OPEN_TOO_LONG, title, message)
                    .to(order == null || order.getAssignee() == null ? null : order.getAssignee().getId()).toHoldersOf(Permissions.WORK_ORDER_MANAGE)
                    .severity(AlertSeverity.WARNING).workOrder(order == null ? null : order.getId())
                    .target(order == null ? NotificationTargetType.MACHINE : NotificationTargetType.WORK_ORDER, order == null ? machineId : order.getId())
                    .dedupe("COLUMN_OPEN_TOO_LONG:" + slotId + ":" + slot.getGatesOpenedAt()));
            log.warn("Machine {} column {} open since {}: reminder sent", machineCode, slot.describeGates(), slot.getGatesOpenedAt());
            sent++;
        }
        return sent;
    }

    // ---- reads ----

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_MAINTENANCE_COMMAND_READ)
    public MaintenanceCommandPageResponse list(UUID machineId, UUID slotId, MaintenanceOperation operation, MaintenanceCommandStatus status,
            Instant from, Instant to, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) throw new BadRequestException("Page must be nonnegative and size between 1 and " + MAX_PAGE_SIZE);
        if (from != null && to != null && !to.isAfter(from)) throw new BadRequestException("to must be after from");
        Specification<MaintenanceCommand> filter = (root, query, cb) -> {
            var predicates = new ArrayList<Predicate>();
            if (machineId != null) predicates.add(cb.equal(root.get("machineId"), machineId));
            if (slotId != null) predicates.add(cb.equal(root.get("slotId"), slotId));
            if (operation != null) predicates.add(cb.equal(root.get("operation"), operation));
            if (status != null) predicates.add(cb.equal(root.get("status"), status));
            if (from != null) predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), from));
            if (to != null) predicates.add(cb.lessThan(root.get("createdAt"), to));
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        var result = commands.findAll(filter, PageRequest.of(page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))));
        return new MaintenanceCommandPageResponse(result.getContent().stream().map(MaintenanceCommandService::response).toList(), page, size,
                result.getTotalElements(), result.getTotalPages());
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_MAINTENANCE_COMMAND_READ)
    public MaintenanceCommandResponse get(UUID id) {
        return response(commands.findDetailsById(id).orElseThrow(() -> new ResourceNotFoundException("Maintenance command not found")));
    }

    static MaintenanceCommandResponse response(MaintenanceCommand c) {
        var item = c.getTargetItem();
        var target = item == null ? null : new MaintenanceCommandResponse.MaintenanceTargetItem(item.getId(), item.getBatch().getProduct().getId(),
                item.getBatch().getProduct().getName(), item.getBatch().getId(), item.getBatch().getBatchCode());
        return new MaintenanceCommandResponse(c.getId(), c.getCommandCode(), c.getMachineId(), c.getMachine().getCode(), c.getSlotId(),
                c.getSlot() == null ? null : c.getSlot().getSlotCode(), c.getOperation(), c.getStatus(), c.getReason(), c.getNote(), target,
                actor(c.getRequestedBy()), c.getWorkOrderId(), c.getAttemptCount(), c.getCreatedAt(), c.getSentAt(), c.getAcceptedAt(), c.getFinishedAt(),
                c.getFailureReason(), c.getRemovedCount(), c.getReconciliationOutcome(), actor(c.getReconciledBy()), c.getReconciledAt(),
                c.getTaskId(), c.getParentCommandId(), c.getBowlCount(), c.isCountMismatch(), c.getHandedToOrderId(),
                c.getLoads().stream().map(l -> new MaintenanceCommandResponse.MaintenanceLoad(l.getRestockLineId(), l.getBatchId(), l.getBatch().getBatchCode(), l.getQuantity())).toList());
    }

    private static MaintenanceCommandResponse.MaintenanceActor actor(User user) {
        return user == null ? null : new MaintenanceCommandResponse.MaintenanceActor(user.getId(), user.getFullName());
    }

    private User actor() {
        var principal = (AuthenticatedUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        return users.findById(principal.getId()).orElseThrow(() -> new ResourceNotFoundException("Actor not found"));
    }

    private static ConflictException conflict(String code, String message) {
        return new ConflictException(code + ": " + message);
    }

    private String newCode() {
        String code;
        do {
            code = "MC-" + UUID.randomUUID().toString().replace("-", "");
        } while (commands.existsByCommandCode(code));
        return code;
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static Instant notBefore(Instant candidate, Instant floor) {
        return floor != null && candidate.isBefore(floor) ? floor : candidate;
    }
}
