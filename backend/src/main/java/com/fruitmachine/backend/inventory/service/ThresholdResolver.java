package com.fruitmachine.backend.inventory.service;

import com.fruitmachine.backend.config.properties.HealthCheckProperties;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Issue #110: the one rule for "low stock" and "full". Health check, restock suggestions, dashboard and stock map read the configured
 * values with their own query (no extra statement per slot) and resolve them here.
 */
@Component
@RequiredArgsConstructor
@EnableConfigurationProperties(HealthCheckProperties.class)
public class ThresholdResolver {
    private final JdbcTemplate jdbc;
    private final HealthCheckProperties environment;

    /** Slot, else machine, else the system setting, else the environment (only when the settings row is missing). */
    public int lowStock(Integer slot, Integer machine, Integer systemDefault) {
        if (slot != null) return slot;
        if (machine != null) return machine;
        return systemDefault != null ? systemDefault : environment.lowStockThreshold();
    }

    /** Bowls the column should hold after a refill: its target, else its capacity. */
    public static int refillTarget(Integer target, int capacity) {
        return target == null ? capacity : target;
    }

    /** What a machine without a threshold of its own uses. */
    public int systemDefault() {
        List<Integer> rows = jdbc.queryForList("SELECT default_low_stock_threshold FROM inventory_settings", Integer.class);
        return lowStock(null, null, rows.isEmpty() ? null : rows.getFirst());
    }

    /** What a slot of the machine without a threshold of its own uses. */
    public int machineDefault(UUID machineId) {
        return jdbc.query("SELECT m.low_stock_threshold, (SELECT default_low_stock_threshold FROM inventory_settings) FROM machines m WHERE m.id = ?",
                (rs, row) -> lowStock(null, rs.getObject(1, Integer.class), rs.getObject(2, Integer.class)), machineId)
                .stream().findFirst().orElseGet(this::systemDefault);
    }
}
