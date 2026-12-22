-- Issue #91. Two-step column emptying: EMPTY_COLUMN opens both gates of a column and leaves them open (machine_slots.column_open),
-- CLOSE_COLUMN closes them and only then removes the column's bowls from stock. A CLOSE_COLUMN finishes an EMPTY_COLUMN (its parent)
-- and inherits its reason and note; the machine reports how many bowls its sensor counted (bowl_count, informational).

ALTER TABLE machine_slots
    ADD COLUMN column_open BOOLEAN NOT NULL DEFAULT FALSE,
    -- When the column was last seen opening (EMPTY_COLUMN completed or reconciled DONE, or reported open at BOOT).
    ADD COLUMN column_opened_at TIMESTAMPTZ,
    -- Set once per opening when the "column open too long" reminder was sent.
    ADD COLUMN column_open_reminded_at TIMESTAMPTZ,
    ADD CONSTRAINT ck_machine_slots_column_open CHECK (
        column_open = (column_opened_at IS NOT NULL) AND (column_open_reminded_at IS NULL OR column_open));

ALTER TABLE maintenance_commands
    ADD COLUMN parent_command_id UUID REFERENCES maintenance_commands(id) ON DELETE RESTRICT,
    ADD COLUMN bowl_count INTEGER,
    ADD CONSTRAINT ck_maintenance_commands_bowl_count CHECK (bowl_count IS NULL OR bowl_count >= 0),
    -- Only a CLOSE_COLUMN has a parent (the EMPTY_COLUMN it finishes); it has none only when the column was reported open without one.
    ADD CONSTRAINT ck_maintenance_commands_parent CHECK (parent_command_id IS NULL OR operation = 'CLOSE_COLUMN');

ALTER TABLE maintenance_commands DROP CONSTRAINT ck_maintenance_commands_operation;
ALTER TABLE maintenance_commands ADD CONSTRAINT ck_maintenance_commands_operation CHECK (operation IN (
    'REMOVE_ITEM', 'EMPTY_COLUMN', 'CLOSE_COLUMN', 'OPEN_REFILL', 'CLOSE_REFILL', 'RESET'));

-- Removing bowls always says why: CLOSE_COLUMN removes them now (the reason is copied from its EMPTY_COLUMN).
ALTER TABLE maintenance_commands DROP CONSTRAINT ck_maintenance_commands_reason_required;
ALTER TABLE maintenance_commands ADD CONSTRAINT ck_maintenance_commands_reason_required CHECK (
    operation NOT IN ('REMOVE_ITEM', 'EMPTY_COLUMN', 'CLOSE_COLUMN') OR reason IS NOT NULL);

CREATE INDEX ix_maintenance_commands_parent ON maintenance_commands (parent_command_id) WHERE parent_command_id IS NOT NULL;
