package com.fruitmachine.backend.support;

import com.fruitmachine.backend.maintenance.enums.MaintenanceOperation;
import java.util.ArrayList;
import java.util.List;

/**
 * Issue #174: what a machine (firmware 0.5.0) reports for a maintenance command. A gate operation is a list of OPEN_LOWER / CLOSE_LOWER steps
 * with ids {@code <commandCode>-<n>}; RESET (and the retired REMOVE_ITEM) answer with their own type and the command code.
 */
public final class MachineSteps {
    /** One machine report: {@code eventType} and {@code details.commandId}. */
    public record Report(String eventType, String commandId) { }

    private MachineSteps() {
    }

    /** ACCEPTED then COMPLETED of every step, in order (the details of the command, e.g. bowlCount, belong to the last report). */
    public static List<Report> completion(String operation, String commandCode) {
        MaintenanceOperation op = MaintenanceOperation.valueOf(operation);
        var reports = new ArrayList<Report>();
        if (op.steps().isEmpty()) {
            reports.add(new Report(op.commandType() + "_ACCEPTED", commandCode));
            reports.add(new Report(op.commandType() + "_COMPLETED", commandCode));
            return reports;
        }
        for (int i = 0; i < op.steps().size(); i++) {
            String type = op.steps().get(i).commandType();
            String id = MaintenanceOperation.Step.commandId(commandCode, i);
            reports.add(new Report(type + "_ACCEPTED", id));
            reports.add(new Report(type + "_COMPLETED", id));
        }
        return reports;
    }

    /** {@code <type>_<phase>} of the first step (where an operation is accepted, rejected or aborted). */
    public static Report first(String operation, String commandCode, String phase) {
        return step(operation, commandCode, 0, phase);
    }

    /** {@code <type>_<phase>} of step {@code index} (0-based). */
    public static Report step(String operation, String commandCode, int index, String phase) {
        MaintenanceOperation op = MaintenanceOperation.valueOf(operation);
        if (op.steps().isEmpty()) return new Report(op.commandType() + "_" + phase, commandCode);
        return new Report(op.steps().get(index).commandType() + "_" + phase, MaintenanceOperation.Step.commandId(commandCode, index));
    }
}
