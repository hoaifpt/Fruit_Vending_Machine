package com.fruitmachine.backend.machine.enums;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * Issues #191, #195: the one place that knows the columns of a machine: one letter A to Z in hardware order, without gaps. The letter is
 * the slot code, sent to the firmware as columnCode.
 *
 * <pre>
 * A = servo 1 (lower gate) + servo 2 (upper gate), drop switch A
 * B = servo 3 (lower gate) + servo 4 (upper gate), drop switch B
 * C and later: the hardware does not exist yet
 * </pre>
 *
 * The CHECKs ck_machine_slots_column and ck_machines_column_count accept exactly these (tested).
 */
public final class SlotColumn {
    /** The most columns a machine can have. */
    public static final int MAX = 26;
    /** What a machine that does not report its columns can run (firmware 0.5.0). */
    public static final int DEFAULT_SUPPORTED = 2;
    public static final String PATTERN = "[A-Z]";

    private SlotColumn() {
    }

    /** The codes of the first {@code count} columns, in order. */
    public static List<String> first(int count) {
        if (count < 0 || count > MAX) throw new IllegalArgumentException("A machine has at most " + MAX + " columns");
        return IntStream.range(0, count).mapToObj(i -> String.valueOf((char) ('A' + i))).toList();
    }

    /** The first letter not in use; empty when the machine has every column. */
    public static Optional<String> firstFree(Collection<String> used) {
        return first(MAX).stream().filter(code -> !used.contains(code)).findFirst();
    }

    /** Whether the column is one of the first {@code supported}. */
    public static boolean isSupported(String code, int supported) {
        return first(supported).contains(code);
    }
}
