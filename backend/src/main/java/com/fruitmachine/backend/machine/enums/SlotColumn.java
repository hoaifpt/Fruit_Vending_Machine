package com.fruitmachine.backend.machine.enums;

/**
 * Issue #191: the physical columns of a machine, in hardware order. The names are the slot codes, sent to the firmware as columnCode.
 *
 * <pre>
 * A = servo 1 (lower gate) + servo 2 (upper gate), drop switch A
 * B = servo 3 (lower gate) + servo 4 (upper gate), drop switch B
 * </pre>
 *
 * The request pattern of CreateMachineSlotRequest and the CHECK ck_machine_slots_column accept exactly these (tested).
 */
public enum SlotColumn {
    A, B
}
