package com.fruitmachine.backend.machine.service;

import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.machine.repository.MachineSlotRepository;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Issue #118: the one answer to "may this machine sell again": every gate closed, and for a check-out also a bowl in every selling position. */
@Component
@RequiredArgsConstructor
public class Gates {
    public static final String GATES_OPEN = "GATES_OPEN";
    public static final String HEAD_NOT_READY = "HEAD_NOT_READY";
    /** Issue #124: the check-out names open gates COLUMN_OPEN, as the frontend does. */
    public static final String COLUMN_OPEN = "COLUMN_OPEN";
    /** Issue #124: a column control would open a gate that is open already. */
    public static final String GATE_ALREADY_OPEN = "GATE_ALREADY_OPEN";

    private final MachineSlotRepository slots;

    public boolean anyOpen(UUID machineId) {
        return !slots.findWithOpenGates(machineId).isEmpty();
    }

    public void requireClosed(UUID machineId) {
        List<MachineSlot> open = slots.findWithOpenGates(machineId);
        if (!open.isEmpty()) throw new ConflictException(GATES_OPEN + ": close the gates of column " + describe(open) + " first", Map.of(GATES_OPEN, describe(open)));
    }

    /** Both problems in one 409: the codes are the keys of the details. */
    public void requireReadyToSell(UUID machineId) {
        List<MachineSlot> open = slots.findWithOpenGates(machineId);
        List<String> empty = slots.findHeadNotReadyCodes(machineId);
        Map<String, Object> problems = new LinkedHashMap<>();
        if (!open.isEmpty()) problems.put(COLUMN_OPEN, describe(open));
        if (!empty.isEmpty()) {
            problems.put(HEAD_NOT_READY, String.join(", ", empty));
            // Issue #168 (FLOW-4a): the columns, for the frontend's text.
            problems.put("slotCodes", List.copyOf(empty));
        }
        if (problems.isEmpty()) return;
        String message = (open.isEmpty() ? "" : "close the gates of column " + describe(open)) + (open.isEmpty() || empty.isEmpty() ? "" : "; ")
                + (empty.isEmpty() ? "" : "Mở rồi đóng ngăn trên (hoặc Đóng tất cả) để đưa hộp xuống vị trí bán ở ngăn " + String.join(", ", empty));
        String code = problems.keySet().iterator().next();
        throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.valueOf(code), problems, code + ": " + message);
    }

    public static String describe(List<MachineSlot> open) {
        return open.stream().map(MachineSlot::describeGates).collect(Collectors.joining(", "));
    }
}
