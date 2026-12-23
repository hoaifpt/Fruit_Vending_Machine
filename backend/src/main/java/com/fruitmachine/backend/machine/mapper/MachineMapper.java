package com.fruitmachine.backend.machine.mapper;

import com.fruitmachine.backend.inventory.service.ThresholdResolver;
import com.fruitmachine.backend.machine.dto.MachineResponse;
import com.fruitmachine.backend.machine.entity.Machine;
import com.fruitmachine.backend.machine.service.ConnectivityEvaluator;
import com.fruitmachine.backend.media.service.MediaService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class MachineMapper {
    private final ConnectivityEvaluator connectivity;
    private final MediaService media;
    private final ThresholdResolver thresholds;

    public MachineResponse toResponse(Machine machine) {
        return toResponse(machine, thresholds.systemDefault());
    }

    /** For a page: the system default is read once. */
    public MachineResponse toResponse(Machine machine, int defaultThreshold) {
        return new MachineResponse(machine.getId(), machine.getCode(), machine.getName(), machine.getLocation(),
                machine.getStatus(), machine.getTemperatureMin(), machine.getTemperatureMax(),
                machine.getLowStockThreshold(), thresholds.lowStock(null, machine.getLowStockThreshold(), defaultThreshold),
                connectivity.evaluate(machine), machine.getLastSeenAt(),
                machine.getLastHeartbeatAt(), machine.getFirmwareVersion(), machine.getUptimeSeconds(),
                machine.getWifiRssi() == null ? null : machine.getWifiRssi().intValue(), machine.getFreeHeapBytes(), machine.supportedColumns(),
                media.publicUrl(machine.getImageMedia()), media.thumbnailUrl(machine.getImageMedia()), machine.getCreatedAt(), machine.getUpdatedAt(), machine.getEditVersion());
    }
}
