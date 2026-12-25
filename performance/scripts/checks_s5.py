"""S5 post-check (NFR-R1): every webhook delivered 3 times concurrently (issue #47)."""
import csv


def check(folder, psql, payments, deliveries):
    rows = [r for r in csv.DictReader(open(folder / "results.jtl", encoding="utf-8")) if r["label"].startswith("POST /webhooks/payments/mock (burst)")]
    server_errors = [r["responseCode"] for r in rows if r["responseCode"].startswith("5") or not r["responseCode"].isdigit()]
    scope = "transaction_id LIKE 'PERF-S5-%'"
    success = psql(f"SELECT count(*), count(DISTINCT order_id) FROM payments WHERE {scope} AND status = 'SUCCESS'").strip().split("\t")
    per_order = int(psql(f"SELECT count(*) FROM (SELECT order_id FROM payments WHERE order_id IN (SELECT order_id FROM payments WHERE {scope}) "
                         "AND status = 'SUCCESS' GROUP BY order_id HAVING count(*) <> 1) x").strip())
    paid_orders = int(psql(f"SELECT count(*) FROM orders WHERE id IN (SELECT order_id FROM payments WHERE {scope}) "
                           "AND status IN ('PAID','DISPENSING','COMPLETED') AND paid_at IS NOT NULL").strip())
    logs = int(psql(f"SELECT count(*) FROM payment_webhook_logs WHERE order_code IN (SELECT payment_reference FROM payments WHERE {scope})").strip())
    anomalies = int(psql(f"SELECT count(*) FROM audit_logs WHERE entity_id IN (SELECT id FROM payments WHERE {scope})").strip())
    return [
        {"name": "deliveries sent", "ok": len(rows) == deliveries, "detail": f"{len(rows)} of {deliveries}"},
        {"name": "no 5xx", "ok": not server_errors, "detail": f"{len(server_errors)} server errors"},
        {"name": "each payment exactly one SUCCESS", "ok": int(success[0]) == payments and per_order == 0,
         "detail": f"SUCCESS rows={success[0]} for {success[1]} orders, orders with != 1 SUCCESS: {per_order}"},
        {"name": "each order PAID once", "ok": paid_orders == payments, "detail": f"{paid_orders} of {payments} orders PAID or later"},
        {"name": "webhook log rows = deliveries sent", "ok": logs == len(rows), "detail": f"log rows={logs}, deliveries={len(rows)}"},
        {"name": "no anomaly audit (duplicates are idempotent)", "ok": anomalies == 0, "detail": f"{anomalies} audit rows"},
    ]
