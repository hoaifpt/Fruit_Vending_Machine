-- Issue #195. Any number of columns, A to Z in hardware order, and how many of them the machine says it can run.
ALTER TABLE machine_slots
    DROP CONSTRAINT ck_machine_slots_column,
    ADD CONSTRAINT ck_machine_slots_column CHECK (slot_code ~ '^[A-Z]$');

ALTER TABLE machines
    ADD COLUMN column_count INTEGER,   -- reported by the machine (heartbeat, status ONLINE); NULL = not reported
    ADD CONSTRAINT ck_machines_column_count CHECK (column_count BETWEEN 1 AND 26);
