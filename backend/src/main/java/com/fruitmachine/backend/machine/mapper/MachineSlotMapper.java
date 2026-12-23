package com.fruitmachine.backend.machine.mapper;

import com.fruitmachine.backend.inventory.service.ThresholdResolver;
import com.fruitmachine.backend.machine.dto.slot.MachineSlotResponse;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import org.springframework.stereotype.Component;

@Component
public class MachineSlotMapper {
    /** @param inheritedThreshold what a slot of this machine without a threshold uses */
    public MachineSlotResponse toResponse(MachineSlot slot, int inheritedThreshold) {
        // The read-only machineId mirror is not hydrated on a newly persisted entity.
        // A parent proxy's identifier is available without initializing its collections.
        return new MachineSlotResponse(slot.getId(), slot.getMachine().getId(), slot.getSlotCode(),
                slot.getCapacity(), slot.getLowStockThreshold(), slot.getLowStockThreshold() == null ? inheritedThreshold : slot.getLowStockThreshold(),
                slot.getRefillTarget(), ThresholdResolver.refillTarget(slot.getRefillTarget(), slot.getCapacity()), slot.getStatus(), slot.getMachine().supports(slot.getSlotCode()), slot.isLowerOpen(), slot.isUpperOpen(), slot.isHeadReady(), slot.getGatesOpenedAt(), slot.getCreatedAt(), slot.getUpdatedAt(), slot.getEditVersion());
    }
}
