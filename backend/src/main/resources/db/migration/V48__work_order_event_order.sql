-- The history of a work order is read in created_at order. created_at is clock_timestamp() (V36), and a wall clock can step back
-- (time synchronisation of the host or of a container VM): a later event then sorted before an earlier one. Each new event of a work
-- order now gets a created_at strictly after the work order's latest event, so the history is always in insertion order. Existing rows
-- are not changed (the table is append-only).
CREATE FUNCTION work_order_event_after_previous() RETURNS TRIGGER
    LANGUAGE plpgsql
AS $$
DECLARE
    latest TIMESTAMPTZ;
BEGIN
    SELECT max(created_at) INTO latest FROM work_order_events WHERE work_order_id = NEW.work_order_id;
    IF latest IS NOT NULL AND NEW.created_at <= latest THEN
        NEW.created_at := latest + INTERVAL '1 microsecond';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER work_order_events_after_previous
    BEFORE INSERT ON work_order_events
    FOR EACH ROW EXECUTE FUNCTION work_order_event_after_previous();
