-- Issue #87. Environment monitoring is temperature only: remove the humidity alert type, the humidity reading column and the
-- per-machine humidity range. Humidity data is staging / test data only, so deleting it is accepted. Applied migrations
-- (V2, V4, V17) keep their history; this one names humidity only to remove it.

-- 1. HIGH_HUMIDITY alerts and the rows pointing at them. Work orders linked to them stay; only the link row goes.
DELETE FROM notifications WHERE alert_id IN (SELECT id FROM alerts WHERE type = 'HIGH_HUMIDITY');
DELETE FROM work_order_alerts WHERE alert_id IN (SELECT id FROM alerts WHERE type = 'HIGH_HUMIDITY');
DELETE FROM alerts WHERE type = 'HIGH_HUMIDITY';

-- The V17 list without HIGH_HUMIDITY.
ALTER TABLE alerts DROP CONSTRAINT ck_alerts_type;
ALTER TABLE alerts ADD CONSTRAINT ck_alerts_type CHECK (type IN (
    'HIGH_TEMPERATURE', 'LOW_TEMPERATURE', 'MACHINE_OFFLINE',
    'PRODUCT_EXPIRED', 'PRODUCT_EXPIRING', 'DISPENSE_FAILED', 'LOW_STOCK', 'HARDWARE_FAULT'));

-- 2. Readings: humidity-only rows carry no value any more; every reading has a temperature.
DELETE FROM sensor_readings WHERE temperature IS NULL;
ALTER TABLE sensor_readings
    DROP CONSTRAINT ck_sensor_readings_value,
    DROP CONSTRAINT ck_sensor_readings_humidity,
    DROP COLUMN humidity,
    ALTER COLUMN temperature SET NOT NULL;

-- 3. Machine configuration: temperature range only (ck_machines_temperature unchanged).
ALTER TABLE machines
    DROP CONSTRAINT ck_machines_humidity,
    DROP COLUMN humidity_min,
    DROP COLUMN humidity_max;
