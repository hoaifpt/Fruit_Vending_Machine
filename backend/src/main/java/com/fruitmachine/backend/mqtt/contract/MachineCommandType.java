package com.fruitmachine.backend.mqtt.contract;

import java.util.List;

/** {@code payload.type} of a command (contract §3). */
public final class MachineCommandType {
    public static final String DISPENSE = "DISPENSE";
    public static final String MAINTENANCE_REMOVE_ITEM = "MAINTENANCE_REMOVE_ITEM";
    /**
     * Issue #174, contract 1.12.0 (firmware 0.5.0): the only gate commands, one servo each: _LOWER the servo of the lower gate (selling
     * position), _UPPER the servo of the upper gate (the rest of the column). MAINTENANCE_OPEN_REFILL, _CLOSE_REFILL, _EMPTY_COLUMN,
     * _CLOSE_COLUMN and _FEED_ONE are no longer sent.
     */
    public static final String MAINTENANCE_OPEN_LOWER = "MAINTENANCE_OPEN_LOWER";
    public static final String MAINTENANCE_CLOSE_LOWER = "MAINTENANCE_CLOSE_LOWER";
    public static final String MAINTENANCE_OPEN_UPPER = "MAINTENANCE_OPEN_UPPER";
    public static final String MAINTENANCE_CLOSE_UPPER = "MAINTENANCE_CLOSE_UPPER";
    public static final String RESET = "RESET";

    public static final String TYPE_FIELD = "type";
    public static final String COMMAND_ID_FIELD = "commandId";
    public static final String COLUMN_CODE_FIELD = "columnCode";

    public static final List<String> ALL = List.of(DISPENSE, MAINTENANCE_REMOVE_ITEM, MAINTENANCE_OPEN_LOWER, MAINTENANCE_CLOSE_LOWER,
            MAINTENANCE_OPEN_UPPER, MAINTENANCE_CLOSE_UPPER, RESET);

    private MachineCommandType() {
    }
}
