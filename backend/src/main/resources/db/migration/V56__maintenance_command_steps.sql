-- Issue #174 (MQTT contract 1.12.0, firmware 0.5.0): the machine only knows MAINTENANCE_OPEN_LOWER and MAINTENANCE_CLOSE_LOWER for one
-- servo (payload.gate LOWER or UPPER). A gate operation is a fixed list of such steps (MaintenanceOperation.steps()), sent one at a time;
-- step n has the machine command id <command_code>-<n>.
--   step_index   0-based step the machine works on now (or is sent next); advanced when the machine reports a step COMPLETED.
--   step_due_at  not before this time is the current step sent (FEED_ONE keeps the upper gate open feed-hold before closing it).
ALTER TABLE maintenance_commands
    ADD COLUMN step_index SMALLINT NOT NULL DEFAULT 0,
    ADD COLUMN step_due_at TIMESTAMPTZ,
    ADD CONSTRAINT ck_maintenance_commands_step_index CHECK (step_index BETWEEN 0 AND 9);
