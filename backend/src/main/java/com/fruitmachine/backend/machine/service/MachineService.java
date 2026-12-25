package com.fruitmachine.backend.machine.service;

import com.fruitmachine.backend.machine.event.MachineActivatedEvent;
import com.fruitmachine.backend.common.request.OptionQuery;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fruitmachine.backend.audit.entity.AuditLog;
import com.fruitmachine.backend.audit.repository.AuditLogRepository;
import com.fruitmachine.backend.common.code.GeneratedCode;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.common.exception.ResourceNotFoundException;
import com.fruitmachine.backend.machine.dto.*;
import com.fruitmachine.backend.machine.entity.Machine;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.machine.enums.MachineConnectivity;
import com.fruitmachine.backend.machine.enums.MachineStatus;
import com.fruitmachine.backend.machine.enums.SlotColumn;
import com.fruitmachine.backend.machine.enums.SlotStatus;
import com.fruitmachine.backend.machine.event.MachineMaintenanceEnteredEvent;
import com.fruitmachine.backend.machine.mapper.MachineMapper;
import com.fruitmachine.backend.machine.repository.MachineRepository;
import com.fruitmachine.backend.machine.repository.MachineSlotRepository;
import com.fruitmachine.backend.media.entity.MediaFile;
import com.fruitmachine.backend.media.enums.MediaKind;
import com.fruitmachine.backend.media.service.MediaAudit;
import com.fruitmachine.backend.media.service.MediaService;
import jakarta.persistence.criteria.Predicate;
import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import com.fruitmachine.backend.security.permission.Permissions;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
@Validated
public class MachineService {
    private static final Set<String> SORT_FIELDS = Set.of("id", "code", "name", "location", "status", "createdAt", "updatedAt");
    public static final String AUDIT_MAINTENANCE_AUTO = "MACHINE_MAINTENANCE_AUTO";
    public static final String AUDIT_ACTIVATED_AUTO = "MACHINE_ACTIVATED_AUTO";
    public static final String AUDIT_IMAGE_UPDATED = "MACHINE_IMAGE_UPDATED";
    public static final String AUDIT_IMAGE_REMOVED = "MACHINE_IMAGE_REMOVED";
    /** Issue #195: prefix of a generated machine code. */
    private static final String CODE_PREFIX = "FV";
    /** Issue #195: bowls per column when a machine is registered with slotCount only. */
    public static final int DEFAULT_SLOT_CAPACITY = 6;
    private final MachineRepository machines;
    private final MachineSlotRepository slots;
    private final MachineMapper mapper;
    private final com.fruitmachine.backend.audit.service.AuditWriter auditWriter;
    private final ApplicationEventPublisher events;
    private final ConnectivityEvaluator connectivity;
    private final java.time.Clock clock;
    private final com.fruitmachine.backend.workorder.repository.WorkOrderRepository workOrders;
    private final MediaService media;
    private final MediaAudit mediaAudit;
    private final Gates gates;
    private final com.fruitmachine.backend.inventory.service.ThresholdResolver thresholds;
    private final com.fruitmachine.backend.common.time.BusinessCalendar calendar;

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_MACHINE_READ)
    public MachinePageResponse listMachines(int page, int size, MachineStatus status, MachineConnectivity connectivityFilter, String search, String sort) {
        if (page < 0 || size < 1 || size > 100) {
            throw new BadRequestException("Page must be nonnegative and size must be between 1 and 100");
        }
        String needle = search == null ? "" : search.strip().toLowerCase(Locale.ROOT);
        var now = clock.instant();
        if (needle.length() > 200) throw new BadRequestException("Search must not exceed 200 characters");
        var result = machines.findAll((root, query, cb) -> {
            var predicates = new ArrayList<Predicate>();
            if (status != null) predicates.add(cb.equal(root.get("status"), status));
            // Same rules as the connectivity field, as SQL on last_seen_at / last_offline_at: filtered and paged in the database.
            if (connectivityFilter != null) predicates.add(connectivity.predicate(connectivityFilter, root, cb, now));
            if (!needle.isEmpty()) {
                // LOCATE gives literal substring semantics: '%' and '_' are not wildcard input.
                predicates.add(cb.or(cb.greaterThan(cb.locate(cb.lower(root.get("name")), needle), 0),
                        cb.greaterThan(cb.locate(cb.lower(root.get("code")), needle), 0),
                        cb.greaterThan(cb.locate(cb.lower(root.get("location")), needle), 0)));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        }, PageRequest.of(page, size, approvedSort(sort)));
        int defaultThreshold = thresholds.systemDefault();
        return new MachinePageResponse(result.getContent().stream().map(machine -> mapper.toResponse(machine, defaultThreshold)).toList(),
                page, size, result.getTotalElements(), result.getTotalPages());
    }

    /** Issue #107: at most 20 machines for a select box. A machine in MAINTENANCE is a valid choice (work orders, restocking); INACTIVE is not. */
    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_MACHINE_READ)
    public java.util.List<MachineOptionResponse> options(String q, boolean includeInactive) {
        return machines.findOptions(OptionQuery.needle(q), includeInactive, OptionQuery.LIMIT);
    }

    private Sort approvedSort(String input) {
        String[] parts = (input == null ? "createdAt,desc" : input).split(",", -1);
        if (parts.length > 2 || !SORT_FIELDS.contains(parts[0])
                || (parts.length == 2 && !Set.of("asc", "desc").contains(parts[1].toLowerCase(Locale.ROOT)))) {
            throw new BadRequestException("Invalid machine sort; use an approved field and asc or desc");
        }
        Sort result = Sort.by(parts.length == 2 && parts[1].equalsIgnoreCase("desc") ? Sort.Direction.DESC : Sort.Direction.ASC, parts[0]);
        return parts[0].equals("id") ? result : result.and(Sort.by("id"));
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_MACHINE_READ)
    public MachineResponse getMachine(UUID id) {
        return mapper.toResponse(machines.findById(id).orElseThrow(this::notFound));
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    public MachineResponse createMachine(@Valid CreateMachineRequest request) {
        String code = request.code() != null ? request.code() : GeneratedCode.free(CODE_PREFIX, calendar.today(), machines::existsByCode);
        if (request.code() != null && machines.existsByCode(code)) throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.DUPLICATE, java.util.Map.of("field", "code"), "Machine code is already in use");
        Machine machine = new Machine();
        machine.setCode(code);
        applyConfiguration(machine, request.name(), request.location(), request.minTemperature(), request.maxTemperature());
        machine.setStatus(MachineStatus.INACTIVE);
        machines.saveAndFlush(machine);
        if (request.slotCount() != null || request.slotCapacity() != null)
            createColumns(machine, request.slotCount() == null ? SlotColumn.DEFAULT_SUPPORTED : request.slotCount(),
                    request.slotCapacity() == null ? DEFAULT_SLOT_CAPACITY : request.slotCapacity());
        auditWriter.write(com.fruitmachine.backend.audit.service.AuditActions.MACHINE_CREATED, com.fruitmachine.backend.audit.service.AuditActions.MACHINE, machine.getId(), null,
                JsonNodeFactory.instance.objectNode().put("code", code).put("name", com.fruitmachine.backend.audit.service.AuditWriter.text(machine.getName()))
                        .put("location", com.fruitmachine.backend.audit.service.AuditWriter.text(machine.getLocation())).put("status", machine.getStatus().name())
                        .put("columns", slots.findCodesByMachineId(machine.getId()).size()));
        changed(machine.getId());
        return mapper.toResponse(machine);
    }

    /** Issues #191, #195: the first columns, in the transaction of the machine. Their thresholds are inherited. */
    private void createColumns(Machine machine, int count, int capacity) {
        for (String column : SlotColumn.first(count)) {
            var slot = new MachineSlot();
            slot.setMachine(machine);
            slot.setSlotCode(column);
            slot.setCapacity(capacity);
            slot.setStatus(machine.supports(column) ? SlotStatus.ACTIVE : SlotStatus.INACTIVE);
            slots.save(slot);
        }
        slots.flush();
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    public MachineResponse updateMachine(UUID id, @Valid UpdateMachineRequest request) {
        Machine machine = machines.findForUpdateById(id).orElseThrow(this::notFound);
        com.fruitmachine.backend.common.error.Versions.require(request.version(), machine.getEditVersion());
        var changes = new com.fruitmachine.backend.audit.service.AuditChanges().field("name", machine.getName(), request.name()).field("location", machine.getLocation(), request.location())
                .field("temperatureMin", machine.getTemperatureMin(), request.minTemperature()).field("temperatureMax", machine.getTemperatureMax(), request.maxTemperature())
                .field("lowStockThreshold", machine.getLowStockThreshold(), request.lowStockThreshold());
        applyConfiguration(machine, request.name(), request.location(), request.minTemperature(), request.maxTemperature());
        machine.setLowStockThreshold(request.lowStockThreshold());
        machines.flush();
        changes.write(auditWriter, com.fruitmachine.backend.audit.service.AuditActions.MACHINE_UPDATED, com.fruitmachine.backend.audit.service.AuditActions.MACHINE, id, null);
        edited(machine);
        return mapper.toResponse(machine);
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    public MachineResponse updateStatus(UUID id, @Valid UpdateMachineStatusRequest request) {
        Machine machine = machines.findForUpdateById(id).orElseThrow(this::notFound);
        com.fruitmachine.backend.common.error.Versions.require(request.version(), machine.getEditVersion());
        // Issue #66: the machine is being worked on; the check-out reactivates it (issue #109), or the Admin after a cancellation.
        if (request.status() == MachineStatus.ACTIVE && machine.getStatus() != MachineStatus.ACTIVE
                && workOrders.existsByMachineIdAndStatusIn(id, java.util.EnumSet.of(com.fruitmachine.backend.workorder.enums.WorkOrderStatus.IN_PROGRESS)))
            throw new ConflictException("WORK_ORDER_IN_PROGRESS: a work order of this machine is IN_PROGRESS; check out of it or cancel it first");
        // Issues #91, #118: every gate must be closed before the machine sells again.
        if (request.status() == MachineStatus.ACTIVE && machine.getStatus() != MachineStatus.ACTIVE) gates.requireClosed(id);
        var changes = new com.fruitmachine.backend.audit.service.AuditChanges().field("status", machine.getStatus(), request.status());
        machine.setStatus(request.status());
        machines.flush();
        changes.write(auditWriter, com.fruitmachine.backend.audit.service.AuditActions.MACHINE_STATUS_CHANGED, com.fruitmachine.backend.audit.service.AuditActions.MACHINE, id, null);
        edited(machine);
        return mapper.toResponse(machine);
    }

    /** Issue #166: an edit through the API bumps the edit version (the row is locked); system writes never do. */
    private void edited(Machine machine) {
        machines.bumpEditVersion(machine.getId());
        machine.setEditVersion(machine.getEditVersion() + 1);
        changed(machine.getId());
    }

    /** Issue #185: open screens reload the machine. */
    private void changed(UUID machineId) {
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.MACHINE, machineId, machineId));
    }

    /** Issue #80: stores a new machine image (validated before the row lock); the previous one is soft-deleted. */
    @Transactional
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    public MachineResponse replaceImage(UUID id, MultipartFile file) {
        return replaceImage(id, file, null);
    }

    /** Issue #166: {@code version} from the form (null: no check), checked under the row lock before the image is stored. */
    @Transactional
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    public MachineResponse replaceImage(UUID id, MultipartFile file, Long version) {
        var image = media.prepare(file, "file");
        Machine machine = machines.findForUpdateById(id).orElseThrow(this::notFound);
        com.fruitmachine.backend.common.error.Versions.require(version, machine.getEditVersion());
        MediaFile previous = machine.getImageMedia();
        MediaFile stored = media.store(MediaKind.MACHINE_IMAGE, image, id, MediaAudit.actorId());
        machine.setImageMedia(stored);
        media.softDelete(previous);
        machines.flush();
        edited(machine);
        mediaAudit.write(AUDIT_IMAGE_UPDATED, "Machine", id, MediaAudit.describe(previous), MediaAudit.describe(stored));
        return mapper.toResponse(machine);
    }

    /** Issue #80: removes the machine image (soft delete). No image = no change. */
    @Transactional
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    public MachineResponse removeImage(UUID id) {
        return removeImage(id, null);
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    public MachineResponse removeImage(UUID id, Long version) {
        Machine machine = machines.findForUpdateById(id).orElseThrow(this::notFound);
        com.fruitmachine.backend.common.error.Versions.require(version, machine.getEditVersion());
        MediaFile previous = machine.getImageMedia();
        if (previous != null) {
            machine.setImageMedia(null);
            media.softDelete(previous);
            machines.flush();
            edited(machine);
            mediaAudit.write(AUDIT_IMAGE_REMOVED, "Machine", id, MediaAudit.describe(previous), null);
        }
        return mapper.toResponse(machine);
    }

    /**
     * Protects customers after a hardware problem: an ACTIVE machine stops selling until the work order about it is checked
     * out (activateBySystem) or an administrator sets it ACTIVE again (status endpoint, MACHINE_WRITE). Idempotent: MAINTENANCE and INACTIVE machines are left as they are.
     * Called by the system, not by a user, inside the caller's transaction; the caller should already hold the Machine row lock
     * when it holds Order or InventoryItem locks (lock order: Machine first).
     *
     * @return true when the status changed
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean enterMaintenanceBySystem(UUID machineId, String reason) {
        Machine machine = machines.findForUpdateById(machineId).orElseThrow(this::notFound);
        if (machine.getStatus() != MachineStatus.ACTIVE) return false;
        machine.setStatus(MachineStatus.MAINTENANCE);
        machines.flush();
        // user stays NULL: the system made this change.
        auditWriter.writeAs(null, AUDIT_MAINTENANCE_AUTO, "Machine", machineId, JsonNodeFactory.instance.objectNode().put("status", MachineStatus.ACTIVE.name()), JsonNodeFactory.instance.objectNode().put("status", MachineStatus.MAINTENANCE.name()).put("reason", reason), false);
        changed(machineId);
        events.publishEvent(new MachineMaintenanceEnteredEvent(machineId, machine.getCode(), reason));
        return true;
    }

    /**
     * Issue #109: the work at the machine is finished, so a MAINTENANCE machine sells again. ACTIVE and INACTIVE machines are left as they
     * are. The caller holds the Machine row lock and has checked that nobody else works on it and that its columns are closed.
     *
     * @return true when the status changed
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean activateBySystem(UUID machineId, String reason) {
        Machine machine = machines.findForUpdateById(machineId).orElseThrow(this::notFound);
        if (machine.getStatus() != MachineStatus.MAINTENANCE) return false;
        machine.setStatus(MachineStatus.ACTIVE);
        machines.flush();
        // user stays NULL: the system made this change.
        auditWriter.writeAs(null, AUDIT_ACTIVATED_AUTO, "Machine", machineId, JsonNodeFactory.instance.objectNode().put("status", MachineStatus.MAINTENANCE.name()), JsonNodeFactory.instance.objectNode().put("status", MachineStatus.ACTIVE.name()).put("reason", reason), false);
        changed(machineId);
        events.publishEvent(new MachineActivatedEvent(machineId, machine.getCode(), reason));
        return true;
    }

    private void applyConfiguration(Machine machine, String name, String location,
            java.math.BigDecimal minTemperature, java.math.BigDecimal maxTemperature) {
        if (minTemperature.compareTo(maxTemperature) >= 0) {
            String message = "minTemperature must be strictly below maxTemperature";
            throw new BadRequestException(com.fruitmachine.backend.common.error.ErrorCode.THRESHOLD_ORDER, java.util.Map.of("min", minTemperature, "max", maxTemperature), message,
                    java.util.List.of(com.fruitmachine.backend.common.error.FieldErrorItem.of("minTemperature", com.fruitmachine.backend.common.error.ErrorCode.THRESHOLD_ORDER, java.util.Map.of("min", minTemperature, "max", maxTemperature), message)));
        }
        machine.setName(name);
        machine.setLocation(location);
        machine.setTemperatureMin(minTemperature);
        machine.setTemperatureMax(maxTemperature);
    }

    private ResourceNotFoundException notFound() {
        return new ResourceNotFoundException("Machine not found");
    }
}
