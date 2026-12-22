package com.fruitmachine.backend.mqtt.contract;

import java.util.List;

/** {@code payload.type} of a command (contract §3). */
public final class MachineCommandType {
    public static final String DISPENSE = "DISPENSE";
    public static final String MAINTENANCE_REMOVE_ITEM = "MAINTENANCE_REMOVE_ITEM";
    public static final String MAINTENANCE_EMPTY_COLUMN = "MAINTENANCE_EMPTY_COLUMN";
    public static final String MAINTENANCE_CLOSE_COLUMN = "MAINTENANCE_CLOSE_COLUMN";
    public static final String MAINTENANCE_OPEN_REFILL = "MAINTENANCE_OPEN_REFILL";
    public static final String MAINTENANCE_CLOSE_REFILL = "MAINTENANCE_CLOSE_REFILL";
    /** Issue #118, contract 1.10.0 (firmware 0.5.0). */
    public static final String MAINTENANCE_OPEN_LOWER = "MAINTENANCE_OPEN_LOWER";
    public static final String MAINTENANCE_CLOSE_LOWER = "MAINTENANCE_CLOSE_LOWER";
    public static final String MAINTENANCE_FEED_ONE = "MAINTENANCE_FEED_ONE";
    public static final String RESET = "RESET";

    public static final String TYPE_FIELD = "type";
    public static final String COMMAND_ID_FIELD = "commandId";
    public static final String COLUMN_CODE_FIELD = "columnCode";

    public static final List<String> ALL = List.of(DISPENSE, MAINTENANCE_REMOVE_ITEM, MAINTENANCE_EMPTY_COLUMN, MAINTENANCE_CLOSE_COLUMN,
            MAINTENANCE_OPEN_REFILL, MAINTENANCE_CLOSE_REFILL, MAINTENANCE_OPEN_LOWER, MAINTENANCE_CLOSE_LOWER, MAINTENANCE_FEED_ONE, RESET);

    private MachineCommandType() {
    }
}
