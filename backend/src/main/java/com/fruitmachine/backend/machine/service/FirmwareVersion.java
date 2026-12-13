package com.fruitmachine.backend.machine.service;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Issue #118: compares what a machine reports ("0.5.0", "0.5.0-sim"); an unknown or unreadable version is older than everything. */
public final class FirmwareVersion {
    private static final Pattern VERSION = Pattern.compile("^v?(\\d{1,5})\\.(\\d{1,5})(?:\\.(\\d{1,5}))?(?:[-+ ].*)?$");

    private FirmwareVersion() {
    }

    public static boolean atLeast(String reported, int major, int minor, int patch) {
        Matcher match = reported == null ? null : VERSION.matcher(reported.strip());
        if (match == null || !match.matches()) return false;
        int[] have = {Integer.parseInt(match.group(1)), Integer.parseInt(match.group(2)), match.group(3) == null ? 0 : Integer.parseInt(match.group(3))};
        int[] need = {major, minor, patch};
        for (int i = 0; i < 3; i++) if (have[i] != need[i]) return have[i] > need[i];
        return true;
    }

    /** Gates one by one, both gates without a timer, and FEED_ONE (MQTT contract 1.10.0). */
    public static boolean hasColumnControls(String reported) {
        return atLeast(reported, 0, 5, 0);
    }

    /** Opens and closes the upper gate on command, so loads are entered with CLOSE_UPPER. */
    public static boolean hasUpperGate(String reported) {
        return atLeast(reported, 0, 4, 0);
    }
}
