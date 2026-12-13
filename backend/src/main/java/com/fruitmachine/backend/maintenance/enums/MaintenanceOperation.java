package com.fruitmachine.backend.maintenance.enums;

import com.fruitmachine.backend.mqtt.contract.MachineCommandType;

/**
 * What the machine is asked to do (issue #118: six column controls and FEED_ONE); {@link #commandType()} is the MQTT {@code payload.type}
 * (contract §3.2, §3.3). The upper gate and both gates keep the names the firmware knows since 0.4.0.
 */
public enum MaintenanceOperation {
    OPEN_LOWER(MachineCommandType.MAINTENANCE_OPEN_LOWER, true, false),
    CLOSE_LOWER(MachineCommandType.MAINTENANCE_CLOSE_LOWER, true, false),
    OPEN_UPPER(MachineCommandType.MAINTENANCE_OPEN_REFILL, false, true),
    CLOSE_UPPER(MachineCommandType.MAINTENANCE_CLOSE_REFILL, false, true),
    OPEN_ALL(MachineCommandType.MAINTENANCE_EMPTY_COLUMN, true, true),
    CLOSE_ALL(MachineCommandType.MAINTENANCE_CLOSE_COLUMN, true, true),
    /** The upper gate lets one bowl fall into the empty selling position; no stock change. */
    FEED_ONE(MachineCommandType.MAINTENANCE_FEED_ONE, false, false),
    RESET(MachineCommandType.RESET, false, false),
    /** History only (before issue #118): cannot be requested any more. */
    REMOVE_ITEM(MachineCommandType.MAINTENANCE_REMOVE_ITEM, false, false);

    private final String commandType;
    private final boolean lower;
    private final boolean upper;

    MaintenanceOperation(String commandType, boolean lower, boolean upper) {
        this.commandType = commandType;
        this.lower = lower;
        this.upper = upper;
    }

    public String commandType() {
        return commandType;
    }

    /** Moves the lower gate. */
    public boolean lower() {
        return lower;
    }

    /** Moves the upper gate. */
    public boolean upper() {
        return upper;
    }

    public boolean opens() {
        return this == OPEN_LOWER || this == OPEN_UPPER || this == OPEN_ALL;
    }

    /** Safe at any time: never refused because of the state of the column or the tasks. */
    public boolean closes() {
        return this == CLOSE_LOWER || this == CLOSE_UPPER || this == CLOSE_ALL;
    }

    /** Firmware 0.4.0 only moves the upper gate on command; its EMPTY_COLUMN is a timed cycle. */
    public boolean needsColumnControls() {
        return lower || this == FEED_ONE;
    }
}
