package com.fruitmachine.backend.maintenance.enums;

import com.fruitmachine.backend.mqtt.contract.MachineCommandType;
import java.util.List;

/**
 * What the machine is asked to do (issue #118: six column controls and FEED_ONE). Issue #174 (contract 1.12.0, firmware 0.5.0): the machine
 * only knows one command per servo and direction: {@code MAINTENANCE_OPEN_LOWER} / {@code MAINTENANCE_CLOSE_LOWER} for the lower servo,
 * {@code MAINTENANCE_OPEN_UPPER} / {@code MAINTENANCE_CLOSE_UPPER} for the upper one. Every operation is a fixed list of such {@link #steps()},
 * sent one at a time: the next step only after the machine reported the previous one COMPLETED. RESET stays one command; REMOVE_ITEM is history.
 */
public enum MaintenanceOperation {
    OPEN_LOWER(true, false, Step.open(Gate.LOWER)),
    CLOSE_LOWER(true, false, Step.close(Gate.LOWER)),
    OPEN_UPPER(false, true, Step.open(Gate.UPPER)),
    CLOSE_UPPER(false, true, Step.close(Gate.UPPER)),
    OPEN_ALL(true, true, Step.open(Gate.LOWER), Step.open(Gate.UPPER)),
    CLOSE_ALL(true, true, Step.close(Gate.UPPER), Step.close(Gate.LOWER)),
    /** The upper gate lets one bowl fall into the empty selling position (held open feed-hold); no stock change. */
    FEED_ONE(false, false, Step.open(Gate.UPPER), Step.close(Gate.UPPER).afterHold()),
    RESET(false, false),
    /** History only (before issue #118): cannot be requested any more. */
    REMOVE_ITEM(false, false);

    /** One servo of the column. */
    public enum Gate { LOWER, UPPER }

    /**
     * One machine command: the gate turns open or closed. {@code holdBefore}: sent only {@code app.maintenance-command.feed-hold} after the
     * previous step completed (the bowl needs that time to fall into position).
     */
    public record Step(boolean open, Gate gate, boolean holdBefore) {
        static Step open(Gate gate) {
            return new Step(true, gate, false);
        }

        static Step close(Gate gate) {
            return new Step(false, gate, false);
        }

        Step afterHold() {
            return new Step(open, gate, true);
        }

        /** The MQTT {@code payload.type}; its events are {@code <type>_<phase>}. */
        public String commandType() {
            if (gate == Gate.UPPER) return open ? MachineCommandType.MAINTENANCE_OPEN_UPPER : MachineCommandType.MAINTENANCE_CLOSE_UPPER;
            return open ? MachineCommandType.MAINTENANCE_OPEN_LOWER : MachineCommandType.MAINTENANCE_CLOSE_LOWER;
        }

        /** The MQTT {@code payload.commandId} of step {@code index} (0-based) of a command: {@code <commandCode>-<index + 1>}. */
        public static String commandId(String commandCode, int index) {
            return commandCode + "-" + (index + 1);
        }
    }

    private final boolean lower;
    private final boolean upper;
    private final List<Step> steps;

    MaintenanceOperation(boolean lower, boolean upper, Step... steps) {
        this.lower = lower;
        this.upper = upper;
        this.steps = List.of(steps);
    }

    /** The machine commands of a gate operation, in order; empty for RESET and REMOVE_ITEM. */
    public List<Step> steps() {
        return steps;
    }

    /** The MQTT {@code payload.type} of a command without steps (RESET, the retired REMOVE_ITEM). */
    public String commandType() {
        return this == RESET ? MachineCommandType.RESET : MachineCommandType.MAINTENANCE_REMOVE_ITEM;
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

    /** Issue #174: every gate operation is sent as OPEN_/CLOSE_ LOWER / UPPER steps, which only firmware 0.5.0 or newer runs. */
    public boolean needsColumnControls() {
        return !steps.isEmpty();
    }
}
