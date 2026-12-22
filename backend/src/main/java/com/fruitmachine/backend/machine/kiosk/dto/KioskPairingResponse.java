package com.fruitmachine.backend.machine.kiosk.dto;

import com.fruitmachine.backend.machine.enums.MachineStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(description = "The machine's new kiosk key, returned once: store it on the device and send it as X-Kiosk-Key. Never embed it in a build.")
public record KioskPairingResponse(@Schema(example = "fvk_ab12cd34ef56_...") String kioskKey, UUID credentialId, PairedMachine machine) {
    public record PairedMachine(UUID id, String code, String name, MachineStatus status) {
    }
}
