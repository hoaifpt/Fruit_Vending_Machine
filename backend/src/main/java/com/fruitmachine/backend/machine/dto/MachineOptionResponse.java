package com.fruitmachine.backend.machine.dto;

import com.fruitmachine.backend.machine.enums.MachineStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(description = "Issue #107: one choice of a select box.")
public record MachineOptionResponse(UUID id, String code, String name, MachineStatus status) {
}
