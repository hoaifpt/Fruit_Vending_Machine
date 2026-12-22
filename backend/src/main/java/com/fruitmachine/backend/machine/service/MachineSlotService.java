package com.fruitmachine.backend.machine.service;

import com.fruitmachine.backend.common.exception.*;
import com.fruitmachine.backend.machine.dto.slot.*;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.machine.enums.SlotStatus;
import com.fruitmachine.backend.machine.mapper.MachineSlotMapper;
import com.fruitmachine.backend.machine.repository.*;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import jakarta.validation.Valid;
import java.util.Locale;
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
    private final MachineSlotMapper mapper;
    private final Gates gates;
    private final com.fruitmachine.backend.inventory.service.ThresholdResolver thresholds;
    private final org.springframework.context.ApplicationEventPublisher events;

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
        var machine = machines.findById(machineId).orElseThrow(this::machineNotFound);
        if (slots.existsByMachineIdAndSlotCode(machineId, request.slotCode()))
            throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.DUPLICATE, java.util.Map.of("field", "slotCode"), "Slot code is already in use for this machine");
        var slot = new MachineSlot();
        slot.setMachine(machine);
        slot.setSlotCode(request.slotCode());
        slot.setCapacity(request.capacity());
        slot.setStatus(SlotStatus.ACTIVE);
        slots.saveAndFlush(slot);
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
        slot.setCapacity(request.capacity());
        slot.setLowStockThreshold(request.lowStockThreshold());
        slot.setRefillTarget(request.refillTarget());
        slots.flush();
        edited(slot);
        return response(slot);
    }

    @Transactional
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    public MachineSlotResponse updateStatus(UUID machineId, UUID slotId, @Valid UpdateMachineSlotStatusRequest request) {
        requireMachine(machineId);
        var slot = slots.findForUpdateByIdAndMachineId(slotId, machineId).orElseThrow(this::slotNotFound);
        com.fruitmachine.backend.common.error.Versions.require(request.version(), slot.getEditVersion());
        // Issues #91, #118: any open gate of the machine blocks activation (the columns share the bowl sensor).
        if (request.status() == SlotStatus.ACTIVE) gates.requireClosed(machineId);
        slot.setStatus(request.status());
        slots.flush();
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
