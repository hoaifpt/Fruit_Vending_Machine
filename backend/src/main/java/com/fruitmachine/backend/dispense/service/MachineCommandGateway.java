package com.fruitmachine.backend.dispense.service;

/** Transport that hands a dispense command to a machine. Delivery is at-least-once; the firmware ignores repeated codes. */
public interface MachineCommandGateway {
    /**
     * @param columnCode the physical column to release from: the slot code of the command (one letter A to Z)
     * @return true when the transport accepted the command for delivery, false when it is not connected.
     */
    boolean sendDispense(String machineCode, String commandCode, String columnCode);

    /**
     * Issue #64: a maintenance command for one column.
     *
     * @param commandType MAINTENANCE_OPEN_LOWER, _CLOSE_LOWER, _OPEN_UPPER or _CLOSE_UPPER: one servo (contract §3.2, issue #174)
     * @return true when the transport accepted it for delivery; transports without maintenance support return false
     */
    default boolean sendMaintenance(String machineCode, String commandType, String commandCode, String columnCode) {
        return false;
    }

    /** Issue #64: RESET of a controller fault (no column). */
    default boolean sendReset(String machineCode, String commandCode) {
        return false;
    }
}
