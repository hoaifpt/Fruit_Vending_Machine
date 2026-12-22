package com.fruitmachine.backend.alert.service;

import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fruitmachine.backend.alert.dto.LowStockDetails;
import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.alert.enums.AlertType;
import com.fruitmachine.backend.alert.repository.AlertWriter;
import com.fruitmachine.backend.alert.repository.HealthCheckQueries;
import com.fruitmachine.backend.common.time.BusinessCalendar;
import com.fruitmachine.backend.config.properties.HealthCheckProperties;
import com.fruitmachine.backend.config.properties.MachineHealthProperties;
import com.fruitmachine.backend.config.properties.OrderProperties;
import com.fruitmachine.backend.inventory.service.ThresholdResolver;
import com.fruitmachine.backend.machine.entity.Machine;
import com.fruitmachine.backend.machine.enums.MachineConnectivity;
import com.fruitmachine.backend.machine.enums.MachineStatus;
import com.fruitmachine.backend.machine.repository.MachineRepository;
import com.fruitmachine.backend.machine.service.ConnectivityEvaluator;
import com.fruitmachine.backend.mqtt.contract.MachineErrorCode;
import com.fruitmachine.backend.restock.dto.RestockSuggestionResponse.SlotSuggestion;
import com.fruitmachine.backend.restock.service.RestockSuggestionService;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * State-based alerts of one machine (issue #58 §2, §4), in a transaction of its own: raised while the condition holds, resolved by the
 * system when it is gone. A problem that staff resolved by hand while it still holds is raised again as a new alert at the next check
 * (intended: the condition is real).
 */
@Service
@RequiredArgsConstructor
@EnableConfigurationProperties(HealthCheckProperties.class)
public class MachineHealthCheckService {
    private final MachineRepository machines;
    private final HealthCheckQueries queries;
    private final AlertService alerts;
    private final AlertWriter writer;
    private final ConnectivityEvaluator connectivity;
    private final HealthCheckProperties properties;
    private final MachineHealthProperties health;
    private final OrderProperties orders;
    private final ThresholdResolver thresholds;
    private final RestockSuggestionService restock;
    private final BusinessCalendar calendar;
    private final ObjectMapper json;
    private final com.fruitmachine.backend.maintenance.service.MaintenanceCommandService maintenance;
    private final org.springframework.context.ApplicationEventPublisher events;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void checkMachine(UUID machineId, Instant now) {
        Machine machine = machines.findById(machineId).orElse(null);
        if (machine == null || machine.getStatus() == MachineStatus.INACTIVE) return;
        offline(machine, now);
        environment(machine, now);
        slots(machine, now);
        // Issue #91: a column left open too long is reminded once; it is never closed automatically.
        maintenance.remindOpenGates(machine.getId(), now);
    }

    private void offline(Machine machine, Instant now) {
        String key = AlertSpec.machineKey(AlertType.MACHINE_OFFLINE, machine.getId());
        boolean changed;
        if (connectivity.evaluate(machine.getLastSeenAt(), machine.getLastOfflineAt(), now) == MachineConnectivity.OFFLINE) {
            changed = alerts.raise(new AlertSpec(AlertType.MACHINE_OFFLINE, AlertSeverity.WARNING, machine.getId(), null, null, key,
                    AlertTemplates.title(AlertType.MACHINE_OFFLINE, null), AlertTemplates.offline(machine.getCode())), now);
        } else {
            changed = alerts.autoResolve(key, now);
        }
        // Issue #185: a machine that went silent writes nothing itself; this is where open screens learn of it.
        if (changed) events.publishEvent(DataChangedEvent.of(RealtimeTopic.MACHINE, machine.getId(), machine.getId()));
    }

    /**
     * Breach = the latest reading is out of range and every reading since the last in-range one is too, the first of them at least
     * environment-grace old. No reading within offline-after (or no sensor at all): nothing is evaluated, MACHINE_OFFLINE covers it.
     * An open TEMP_SENSOR_ERROR fault skips the temperature evaluation.
     */
    private void environment(Machine machine, Instant now) {
        var env = queries.environment(machine.getId(), machine.getTemperatureMin(), machine.getTemperatureMax());
        Instant fresh = now.minus(health.offlineAfter()), breachedBy = now.minus(properties.environmentGrace());
        boolean sensorFault = writer.isUnresolved(AlertSpec.hardwareKey(machine.getId(), MachineErrorCode.Fault.TEMP_SENSOR_ERROR.name()));
        if (env.temperatureAt() != null && !env.temperatureAt().isBefore(fresh) && !sensorFault) {
            temperature(machine, AlertType.HIGH_TEMPERATURE, env.highSince(), breachedBy, env, now);
            temperature(machine, AlertType.LOW_TEMPERATURE, env.lowSince(), breachedBy, env, now);
        }
    }

    /**
     * A temperature breach is a CRITICAL alert only: the machine keeps selling (decided 2026-12-22, issue #174; before, BM04 F-06 put it in
     * MAINTENANCE). Back in range resolves the alert.
     */
    private void temperature(Machine machine, AlertType type, Instant since, Instant breachedBy, HealthCheckQueries.Environment env, Instant now) {
        String key = AlertSpec.machineKey(type, machine.getId());
        if (since == null) {
            alerts.autoResolve(key, now);
        } else if (!since.isAfter(breachedBy)) {
            alerts.raiseProtecting(new AlertSpec(type, AlertSeverity.CRITICAL, machine.getId(), null, null, key, AlertTemplates.title(type, null),
                    AlertTemplates.temperature(machine.getCode(), env.temperature(), machine.getTemperatureMin(), machine.getTemperatureMax(), now,
                            calendar.zone())), false, now);
        }
    }

    private static LowStockDetails details(long sellable, int threshold, SlotSuggestion slot) {
        var product = slot.suggestedProduct();
        var batch = slot.suggestedBatch();
        return new LowStockDetails(sellable, threshold, slot.refillTarget(), slot.suggestedLoadQuantity(), slot.suggestedAction(),
                product == null ? null : product.id(), product == null ? null : product.name(), batch == null ? null : batch.id(),
                batch == null ? null : batch.code(), batch == null ? null : batch.expiresAt(), slot.batchShort());
    }

    private void slots(Machine machine, Instant now) {
        var conditions = queries.slots(machine.getId(), now, now.plus(orders.reservationTtl()), now.plus(properties.expiringWithin()));
        Map<UUID, SlotSuggestion> suggestions = null;
        for (var slot : conditions) {
            String low = AlertSpec.slotKey(AlertType.LOW_STOCK, slot.slotId());
            int threshold = thresholds.lowStock(slot.slotThreshold(), slot.machineThreshold(), slot.systemThreshold());
            if ("ACTIVE".equals(slot.slotStatus()) && slot.sellable() <= threshold) {
                // Issue #110: what to load, computed once per run and only when some slot of the machine is low.
                if (suggestions == null) suggestions = restock.compute(machine.getId()).slots().stream().collect(Collectors.toMap(SlotSuggestion::slotId, s -> s));
                var suggestion = suggestions.get(slot.slotId());
                alerts.raise(new AlertSpec(AlertType.LOW_STOCK, AlertSeverity.WARNING, machine.getId(), slot.slotId(), null, low,
                        AlertTemplates.title(AlertType.LOW_STOCK, null), AlertTemplates.lowStock(machine.getCode(), slot.sellable(), suggestion, calendar.zone()),
                        json.valueToTree(details(slot.sellable(), threshold, suggestion))), now);
            } else {
                alerts.autoResolve(low, now);
            }
            String expiring = AlertSpec.slotKey(AlertType.PRODUCT_EXPIRING, slot.slotId());
            if (slot.expiring() > 0) {
                alerts.raise(new AlertSpec(AlertType.PRODUCT_EXPIRING, AlertSeverity.INFO, machine.getId(), slot.slotId(), null, expiring,
                        AlertTemplates.title(AlertType.PRODUCT_EXPIRING, null), AlertTemplates.expiring(machine.getCode(), slot.slotCode(), slot.expiring())), now);
            } else {
                alerts.autoResolve(expiring, now);
            }
            String expired = AlertSpec.slotKey(AlertType.PRODUCT_EXPIRED, slot.slotId());
            if (slot.expired() > 0) {
                alerts.raise(new AlertSpec(AlertType.PRODUCT_EXPIRED, AlertSeverity.WARNING, machine.getId(), slot.slotId(), null, expired,
                        AlertTemplates.title(AlertType.PRODUCT_EXPIRED, null), AlertTemplates.expired(machine.getCode(), slot.slotCode(), slot.expired())), now);
            } else {
                alerts.autoResolve(expired, now);
            }
        }
    }
}
