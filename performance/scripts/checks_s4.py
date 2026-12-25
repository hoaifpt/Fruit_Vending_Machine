"""S4 post-check (NFR-R1): reservation contention on one machine / one product (issue #47)."""
import csv


def check(folder, psql, threads):
    codes = [r["responseCode"] for r in csv.DictReader(open(folder / "results.jtl", encoding="utf-8")) if r["label"].startswith("POST /kiosk/orders")]
    created, conflicts, limited = codes.count("201"), codes.count("409"), codes.count("429")
    other = [c for c in codes if c not in ("201", "409", "429")]
    machine = "(SELECT id FROM machines WHERE code = 'PERF-CONT')"
    heads = int(psql(f"SELECT count(*) FROM machine_slots WHERE machine_id = {machine}").strip())
    over_reserved = int(psql(f"SELECT count(*) FROM (SELECT slot_id FROM inventory_items WHERE status = 'RESERVED' AND slot_id IN "
                             f"(SELECT id FROM machine_slots WHERE machine_id = {machine}) GROUP BY slot_id HAVING count(*) > 1) x").strip())
    reserved = int(psql(f"SELECT count(*) FROM inventory_items i JOIN machine_slots s ON s.id = i.slot_id WHERE s.machine_id = {machine} AND i.status = 'RESERVED'").strip())
    pending = int(psql(f"SELECT count(*) FROM orders WHERE machine_id = {machine} AND status = 'PENDING_PAYMENT'").strip())
    duplicates = int(psql("SELECT count(*) FROM (SELECT inventory_item_id FROM order_item_allocations WHERE status IN ('RESERVED','DISPENSED') "
                          "GROUP BY inventory_item_id HAVING count(*) > 1) x").strip())
    # ORDER_MAX_OPEN_PER_MACHINE = 1 (as in production): one customer at a time, whatever the number of columns.
    expected = min(threads, heads, 1)
    return [
        {"name": "requests sent", "ok": len(codes) == threads, "detail": f"{len(codes)} of {threads}"},
        {"name": "exactly one 201 (one open order per machine)", "ok": created == expected, "detail": f"201={created}, expected {expected} (N={threads}, heads={heads})"},
        # All requests carry the key of one kiosk: the order limit (10 per minute and key) answers 429 to the others.
        {"name": "the rest refused with 409 or 429, no other status", "ok": conflicts + limited == threads - expected and not other, "detail": f"409={conflicts}, 429={limited}, other={other}"},
        {"name": "no slot with > 1 RESERVED item", "ok": over_reserved == 0, "detail": f"{over_reserved} slots"},
        {"name": "RESERVED items = successful orders", "ok": reserved == created == pending, "detail": f"reserved={reserved}, pending orders={pending}, 201={created}"},
        {"name": "no live allocation duplicates", "ok": duplicates == 0, "detail": f"{duplicates} items"},
    ]
