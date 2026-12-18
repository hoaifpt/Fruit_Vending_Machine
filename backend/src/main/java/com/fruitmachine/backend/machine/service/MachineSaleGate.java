package com.fruitmachine.backend.machine.service;

import com.fruitmachine.backend.machine.entity.Machine;
import com.fruitmachine.backend.machine.enums.MachineConnectivity;
import com.fruitmachine.backend.machine.enums.MachineStatus;
import com.fruitmachine.backend.machine.enums.SaleBlockReason;
import java.time.Instant;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Issue #151: a machine sells when it is ACTIVE and connected (ONLINE, or WARNING: one late heartbeat is normal and turns OFFLINE after the
 * offline threshold). OFFLINE and NEVER_SEEN machines could not dispense, so they take no order. The kiosk catalog and order creation use
 * this one rule.
 */
@Component
@RequiredArgsConstructor
public class MachineSaleGate {
    private final ConnectivityEvaluator connectivity;

    /** Why the machine takes no order at {@code now}; empty when it sells. */
    public Optional<SaleBlockReason> check(Machine machine, Instant now) {
        if (machine.getStatus() == MachineStatus.MAINTENANCE) return Optional.of(SaleBlockReason.MAINTENANCE);
        if (machine.getStatus() != MachineStatus.ACTIVE) return Optional.of(SaleBlockReason.INACTIVE);
        MachineConnectivity state = connectivity.evaluate(machine.getLastSeenAt(), machine.getLastOfflineAt(), now);
        return state == MachineConnectivity.ONLINE || state == MachineConnectivity.WARNING ? Optional.empty() : Optional.of(SaleBlockReason.OFFLINE);
    }
}
