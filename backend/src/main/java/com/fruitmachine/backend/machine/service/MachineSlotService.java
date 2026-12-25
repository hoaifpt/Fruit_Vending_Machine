package com.fruitmachine.backend.machine.service;

import com.fruitmachine.backend.common.error.ErrorCode;
import com.fruitmachine.backend.common.exception.*;
import com.fruitmachine.backend.inventory.repository.InventoryItemRepository;
import com.fruitmachine.backend.inventory.service.InventoryLoader;
import com.fruitmachine.backend.machine.dto.slot.*;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.machine.enums.SlotColumn;
import com.fruitmachine.backend.machine.enums.SlotStatus;
import com.fruitmachine.backend.machine.mapper.MachineSlotMapper;
import com.fruitmachine.backend.machine.repository.*;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import jakarta.validation.Valid;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import com.fruitmachine.backend.security.permission.Permissions;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

@Service
@RequiredArgsConstructor
@Validated
public class MachineSlotService {
    private static final Set<String> SORT_FIELDS = Set.of("id", "slotCode", "capacity", "status", "createdAt", "updatedAt");
    private final MachineRepository machines;
    private final MachineSlotRepository slots;
    private final InventoryItemRepository items;
    private final MachineSlotMapper mapper;
    private final Gates gates;
    private final com.fruitmachine.backend.inventory.service.ThresholdResolver thresholds;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final com.fruitmachine.backend.audit.service.AuditWriter auditWriter;

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_MACHINE_READ)
    public MachineSlotPageResponse listSlots(UUID machineId, int page, int size, SlotStatus status, String sort) {
        if (page < 0 || size < 1 || size > 100)
            throw new BadRequestException("Page must be nonnegative and size must be between 1 and 100");
        requireMachine(machineId);
        var pageable = PageRequest.of(page, size, approvedSort(sort));
        var result = status == null ? slots.findByMachineId(machineId, pageable) : slots.findByMachineIdAndStatus(machineId, status, pageable);
        int inherited = thresholds.machineDefault(machineId);
        return new MachineSlotPageResponse(result.getContent().stream().map(slot -> mapper.toResponse(slot, inherited)).toList(),
                page, size, result.getTotalElements(), result.getTotalPages());
    }

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_MACHINE_READ)
    public MachineSlotResponse getSlot(UUID machineId, UUID slotId) {
        requireMachine(machineId);
        return response(slots.findByIdAndMachineId(slotId, machineId).orElseThrow(this::slotNotFound));
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    public MachineSlotResponse createSlot(UUID machineId, @Valid CreateMachineSlotRequest request) {
        // Issue #195: locked while the letter is chosen, so two requests at once get two letters.
        var machine = machines.findForUpdateById(machineId).orElseThrow(this::machineNotFound);
        var used = slots.findCodesByMachineId(machineId);
        String next = SlotColumn.firstFree(used).orElseThrow(() -> new ConflictException(ErrorCode.SLOT_LIMIT_REACHED, Map.of("max", SlotColumn.MAX),
                "SLOT_LIMIT_REACHED: a machine has at most " + SlotColumn.MAX + " columns"));
        if (request.slotCode() != null && used.contains(request.slotCode()))
            throw new ConflictException(ErrorCode.DUPLICATE, Map.of("field", "slotCode"), "Slot code is already in use for this machine");
        if (request.slotCode() != null && !request.slotCode().equals(next))
            throw new ConflictException(ErrorCode.SLOT_CODE_OUT_OF_ORDER, Map.of("expected", next),
                    "SLOT_CODE_OUT_OF_ORDER: columns are added in order; the next one is " + next);
        var slot = new MachineSlot();
        slot.setMachine(machine);
        slot.setSlotCode(next);
        slot.setCapacity(request.capacity());
        slot.setStatus(machine.supports(next) ? SlotStatus.ACTIVE : SlotStatus.INACTIVE);
        slots.saveAndFlush(slot);
        auditWriter.write(com.fruitmachine.backend.audit.service.AuditActions.MACHINE_SLOT_CREATED, com.fruitmachine.backend.audit.service.AuditActions.MACHINE, machineId, null,
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("slotCode", next).put("capacity", slot.getCapacity()).put("status", slot.getStatus().name()));
        changed(machineId);
        return response(slot);
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    public MachineSlotResponse updateSlot(UUID machineId, UUID slotId, @Valid UpdateMachineSlotRequest request) {
        requireMachine(machineId);
        var slot = slots.findForUpdateByIdAndMachineId(slotId, machineId).orElseThrow(this::slotNotFound);
        com.fruitmachine.backend.common.error.Versions.require(request.version(), slot.getEditVersion());
        atMostCapacity("lowStockThreshold", request.lowStockThreshold(), request.capacity());
        atMostCapacity("refillTarget", request.refillTarget(), request.capacity());
        requireRoomForStock(slot, request.capacity());
        var changes = new com.fruitmachine.backend.audit.service.AuditChanges().field("capacity", slot.getCapacity(), request.capacity())
                .field("lowStockThreshold", slot.getLowStockThreshold(), request.lowStockThreshold()).field("refillTarget", slot.getRefillTarget(), request.refillTarget());
        slot.setCapacity(request.capacity());
        slot.setLowStockThreshold(request.lowStockThreshold());
        slot.setRefillTarget(request.refillTarget());
        slots.flush();
        changes.write(auditWriter, com.fruitmachine.backend.audit.service.AuditActions.MACHINE_SLOT_UPDATED, com.fruitmachine.backend.audit.service.AuditActions.MACHINE, machineId, slot.getSlotCode());
        edited(slot);
        return response(slot);
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    public MachineSlotResponse updateStatus(UUID machineId, UUID slotId, @Valid UpdateMachineSlotStatusRequest request) {
        boolean activate = request.status() == SlotStatus.ACTIVE;
        // Issue #195: the shared lock (before the slot's) keeps the machine from reporting fewer columns while one is activated.
        var machine = (activate ? machines.findForShareById(machineId) : machines.findById(machineId)).orElseThrow(this::machineNotFound);
        var slot = slots.findForUpdateByIdAndMachineId(slotId, machineId).orElseThrow(this::slotNotFound);
        com.fruitmachine.backend.common.error.Versions.require(request.version(), slot.getEditVersion());
        if (activate && !machine.supports(slot.getSlotCode()))
            throw new ConflictException(ErrorCode.COLUMN_NOT_SUPPORTED, Map.of("slotCode", slot.getSlotCode(), "supported", machine.supportedColumns()),
                    "COLUMN_NOT_SUPPORTED: the machine runs " + machine.supportedColumns() + " column(s); " + slot.getSlotCode() + " cannot be activated");
        // Issues #91, #118: any open gate of the machine blocks activation (the columns share the bowl sensor).
        if (activate) gates.requireClosed(machineId);
        var changes = new com.fruitmachine.backend.audit.service.AuditChanges().field("status", slot.getStatus(), request.status());
        slot.setStatus(request.status());
        slots.flush();
        changes.write(auditWriter, com.fruitmachine.backend.audit.service.AuditActions.MACHINE_SLOT_STATUS_CHANGED, com.fruitmachine.backend.audit.service.AuditActions.MACHINE, machineId, slot.getSlotCode());
        edited(slot);
        return response(slot);
    }

    /** Issue #166: an edit through the API bumps the edit version (the row is locked); system writes never do. */
    private void edited(com.fruitmachine.backend.machine.entity.MachineSlot slot) {
        slots.bumpEditVersion(slot.getId());
        slot.setEditVersion(slot.getEditVersion() + 1);
        changed(slot.getMachine().getId());
    }

    /** Issue #185: open screens reload the machine with its columns. */
    private void changed(UUID machineId) {
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.MACHINE, machineId, machineId));
    }

    private MachineSlotResponse response(MachineSlot slot) {
        return mapper.toResponse(slot, thresholds.machineDefault(slot.getMachine().getId()));
    }

    /** Issue #195: the slot is locked, as for every load. A column that is over its capacity already may keep or raise it. */
    private void requireRoomForStock(MachineSlot slot, int capacity) {
        if (capacity >= slot.getCapacity()) return;
        long physical = items.countBySlotIdAndStatusIn(slot.getId(), InventoryLoader.PHYSICAL);
        if (capacity < physical)
            throw new ConflictException(ErrorCode.CAPACITY_BELOW_STOCK, Map.of("slotCode", slot.getSlotCode(), "capacity", capacity, "physical", physical),
                    "CAPACITY_BELOW_STOCK: column " + slot.getSlotCode() + " holds " + physical + " bowl(s); the capacity cannot be " + capacity);
    }

    private static void atMostCapacity(String field, Integer value, int capacity) {
        if (value != null && value > capacity)
            throw new BadRequestException(field + " must not exceed the capacity", java.util.Map.of(field, "at most the capacity " + capacity));
    }

    private Sort approvedSort(String input) {
        String[] parts = (input == null ? "slotCode,asc" : input).split(",", -1);
        if (parts.length > 2 || !SORT_FIELDS.contains(parts[0])
                || (parts.length == 2 && !Set.of("asc", "desc").contains(parts[1].toLowerCase(Locale.ROOT))))
            throw new BadRequestException("Invalid slot sort; use an approved field and asc or desc");
        Sort result = Sort.by(parts.length == 2 && parts[1].equalsIgnoreCase("desc") ? Sort.Direction.DESC : Sort.Direction.ASC, parts[0]);
        return parts[0].equals("id") ? result : result.and(Sort.by("id"));
    }
    private void requireMachine(UUID machineId) {
        if (!machines.existsById(machineId)) throw machineNotFound();
    }
    private ResourceNotFoundException machineNotFound() {
        return new ResourceNotFoundException("Machine not found");
    }
    private ResourceNotFoundException slotNotFound() {
        return new ResourceNotFoundException("Slot not found in specified machine");
    }
}
