package com.fruitmachine.backend.mqtt.contract;

import java.util.Map;
import java.util.UUID;

/** Builds command envelopes as published by the backend (contract §2-§3). */
public final class MachineCommands {
    private MachineCommands() {
    }

    /** @param columnCode slot code of the column that holds the bowl, "A" or "B" */
    public static Map<String, Object> dispense(String machineCode, String commandId, String columnCode) {
        return Map.of(
                MqttContract.SCHEMA_VERSION_FIELD, MqttContract.SCHEMA_VERSION,
                MqttContract.MESSAGE_ID_FIELD, UUID.randomUUID().toString(),
                MqttContract.MACHINE_CODE_FIELD, machineCode,
                MqttContract.PAYLOAD_FIELD, Map.of(
                        MachineCommandType.TYPE_FIELD, MachineCommandType.DISPENSE,
                        MachineCommandType.COMMAND_ID_FIELD, commandId,
                        MachineCommandType.COLUMN_CODE_FIELD, columnCode));
    }

    /** Issue #64: {@code MAINTENANCE_*} command for one column. */
    public static Map<String, Object> maintenance(String machineCode, String commandType, String commandId, String columnCode) {
        return maintenance(machineCode, commandType, commandId, columnCode, null);
    }

    /** Issue #174: a gate command for one servo; {@code gate} LOWER or UPPER (null: left out, the firmware takes LOWER). */
    public static Map<String, Object> maintenance(String machineCode, String commandType, String commandId, String columnCode, String gate) {
        if (!commandType.startsWith("MAINTENANCE_") || !MachineCommandType.ALL.contains(commandType))
            throw new IllegalArgumentException("Not a maintenance command type: " + commandType);
        var payload = new java.util.LinkedHashMap<String, Object>();
        payload.put(MachineCommandType.TYPE_FIELD, commandType);
        payload.put(MachineCommandType.COMMAND_ID_FIELD, commandId);
        payload.put(MachineCommandType.COLUMN_CODE_FIELD, columnCode);
        if (gate != null) payload.put(MachineCommandType.GATE_FIELD, gate);
        return envelope(machineCode, payload);
    }

    /** Issue #64: RESET (no column). */
    public static Map<String, Object> reset(String machineCode, String commandId) {
        return envelope(machineCode, Map.of(MachineCommandType.TYPE_FIELD, MachineCommandType.RESET, MachineCommandType.COMMAND_ID_FIELD, commandId));
    }

    private static Map<String, Object> envelope(String machineCode, Map<String, Object> payload) {
        return Map.of(
                MqttContract.SCHEMA_VERSION_FIELD, MqttContract.SCHEMA_VERSION,
                MqttContract.MESSAGE_ID_FIELD, UUID.randomUUID().toString(),
                MqttContract.MACHINE_CODE_FIELD, machineCode,
                MqttContract.PAYLOAD_FIELD, payload);
    }
}
