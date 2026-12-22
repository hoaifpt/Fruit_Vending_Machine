# Fruit Vending Machine System - Project Context

## 1. Overview

The Fruit Vending Machine System is an IoT-based vending platform for selling prepared fruit bowls.

The system consists of:

```text
Kiosk / Touchscreen ── Serial/USB ── ESP32 / Motors / Sensors
        │
        │ REST / backend status channel
        ▼
     Backend ── PostgreSQL
        ├────── Payment Provider (verified webhook)
        └────── Management Web Application
```

The backend is responsible for business logic, inventory, machine management, environmental monitoring, orders, payments and dispensing coordination.

---

## 2. Hardware

Each vending machine may contain:

- ESP32 controller
- Touchscreen
- Refrigerated compartment
- Temperature sensor
- Product slots
- Motor/servo dispensing mechanism
- Sensors required to detect machine/dispensing state

The machine does NOT accept cash.

Payment is performed electronically using QR-based payment.

---

## 3. User Types

The management system currently supports:

### ADMIN

Responsible for:

- user management
- machine management
- product management
- system monitoring
- inventory oversight
- payment monitoring
- reports
- configuration

### STAFF

Responsible for operational activities such as:

- viewing assigned/available machines
- inventory management
- refilling products
- managing product batches
- monitoring expiration
- monitoring temperature
- handling operational alerts

Issue #136 (X4, V47): STAFF reads stock read-only (no INVENTORY_WRITE) and only for the machines of their ASSIGNED / ACCEPTED /
IN_PROGRESS work orders (`MachineScope`); orders only the DISPENSE_FAILED ones of those machines (or one they handed over). Admins read everything.

ADMIN is a superset of STAFF (issue #104, V34): it holds every permission. STAFF holds a fixed field set. Both sets are written by
migrations only; there is no permission editing API. The web reads the caller's real permissions from `GET /api/v1/auth/me`.

Physical column operations (issues #89, #132) need an IN_PROGRESS work order of that machine and are done by its assignee only (Staff or
Admin); an Administrator takes over by reassigning the work order to themself. Another caller who can see the work order gets 403
NOT_ASSIGNEE, one who cannot gets 404. The history records who really did it. Since issue #93 each operation must also belong to an OPEN task of that work order on that slot (work orders
started before #93 keep the old rule):

| Operation | Permission | ADMIN | STAFF |
| --- | --- | :-: | :-: |
| OPEN / CLOSE of LOWER, UPPER, ALL and FEED_ONE (maintenance command, `workOrderId` required) | `MAINTENANCE_COMMAND_EXECUTE` | ✓ | ✓ |
| reconcile a maintenance command | `MAINTENANCE_COMMAND_EXECUTE` | ✓ | ✓ |
| manual removal `POST /api/v1/inventory/{id}/remove` (`workOrderId` required) | `INVENTORY_REMOVE_EXECUTE` | ✓ | ✓ |
| RESET a controller fault | `MACHINE_RESET` | ✓ | |
| read maintenance commands | `MAINTENANCE_COMMAND_READ` | ✓ | ✓ |

Marking a work order task done / skipped / reopened stays with the assignee (an Admin takes the work order first).

Work order lifecycle (issue #109): OPEN → ASSIGNED → ACCEPTED → IN_PROGRESS → DONE. The assignee accepts or declines (with a reason), checks in
with a photo (the machine stops selling) and checks out with a photo; the work is DONE at once, linked alerts are resolved and the machine sells
again unless someone else still works on it. There is no Admin review. An Admin does the work themself with `selfAssign: true` ("Tự làm").

Issue #10 establishes ADMIN/STAFF method authorization infrastructure with independent
roles. Role policies for each business use case belong to its dedicated issue.

---

## 4. Customer Purchase Flow

Target purchase flow:

```text
1. Customer selects products on kiosk
2. Kiosk -> POST /api/v1/orders
3. Backend checks/reserves inventory and creates Order = PENDING_PAYMENT
4. Backend creates QR payment
5. Kiosk displays QR
6. Customer pays
7. Payment Provider -> Webhook -> Backend
8. Backend verifies payment -> Order = PAID
9. Kiosk receives backend-confirmed PAID and a backend-issued dispense command
10. Kiosk -> Serial/USB: DISPENSE <commandId> <slot=A2>
11. ESP32 drives motor and checks physical result
12. ESP32 -> Kiosk: DISPENSE_SUCCESS <commandId>
13. Kiosk -> Backend: correlated dispense result
14. Backend validates result and atomically updates:
    DispenseCommand = SUCCESS, InventoryItem = SOLD, Order = COMPLETED
```

The backend is authoritative for order and payment state.

Kiosk relays only a backend-authorized command after verified payment; it cannot
invent command IDs, select a different slot, or mark an order PAID. Backend creates
and persists DispenseCommand before exposing it to the kiosk. The exact claim/status
channel will be designed in its issue; polling/push transport is not implemented yet.

One order buys exactly one bowl (issue #35): one order -> one allocation -> one dispense command -> one slot,
so completing the order collapses to that single command; record its result idempotently.
Use the existing DISPENSING state while fulfillment is in progress. Failure, timeout,
disconnect and ambiguous physical outcomes require reconciliation, not blind resend.

---

## 5. Inventory Model

Inventory is tracked at the individual fruit bowl level.

```text
Product
   ↓
ProductBatch
   ↓
InventoryItem
   ↓
MachineSlot
   ↓
Machine
```

Example:

```text
Mixed Fruit Bowl
       │
       └── Batch B20261003
               │
               ├── InventoryItem #1
               ├── InventoryItem #2
               └── InventoryItem #3
```

Each `InventoryItem` represents ONE physical fruit bowl.

Inventory must NOT be represented only by a numeric slot quantity.

This is required because fruit bowls have expiration information and individual lifecycle states.

---

## 6. Expiration

A ProductBatch contains:

- manufactured time
- expiration time

Expiration monitoring must eventually distinguish:

```text
fresh -> expiring soon -> expired (derived from ProductBatch.expires_at)
```

Expired inventory cannot be sold.

"Expiring soon" is a derived display/alert condition, not an InventoryStatus value.
See DATABASE.md for the actual CHECK states. Always check expires_at on reservation
and fulfillment; do not wait for a scheduled job to change AVAILABLE to EXPIRED.

Expiration monitoring and alert generation will be implemented in dedicated issues.

---

## 7. Environmental Monitoring

ESP32 reports the temperature only (issue #87):

Example telemetry:

```json
{
  "machineCode": "VM001",
  "temperature": 4.7,
  "timestamp": "..."
}
```

Sensor readings are stored historically.

The backend will later detect conditions such as:

- high temperature
- low temperature
- machine offline

Environmental alert rules belong to dedicated monitoring/alert features.

---

## 8. Payment

The system supports electronic payment only.

Potential providers include:

- PayOS
- MoMo
- VNPay

Payment architecture must support provider abstraction.

Important rules:

- backend verifies payment
- clients cannot mark orders as paid
- ESP32 cannot mark orders as paid
- webhook processing must be idempotent
- multiple payment attempts for one order may exist
- payment history must be preserved

---

## 9. IoT Communication

Dispense commands and results use Backend -> MQTT broker -> ESP32 (decision of 2026-10-23); USB Serial is a
firmware test/calibration channel only. The MQTT contract is `api-contract/mqtt-contract.md` (v1.0.0, issue #49):

```text
vending/{machineCode}/commands    backend -> machine   (machineCode = machines.code = broker username)
vending/{machineCode}/events      machine -> backend
vending/{machineCode}/status      machine -> backend
vending/{machineCode}/heartbeat   machine -> backend   (backend: presence + diagnostics, #53)
vending/{machineCode}/telemetry   machine -> backend   (backend stores readings, #53; firmware sensor pending)
```

Every message and error code carries an implementation status in the contract; later machine issues
(3.3-3.7, 4.2) and firmware changes are built against it. Serial examples above are not part of the contract.

---

## 10. Backend Technology

Current backend stack:

- Java 21
- Spring Boot
- Maven
- PostgreSQL 18
- Spring Data JPA
- Hibernate
- Flyway
- Jakarta Validation
- Lombok
- Spring Boot Actuator
- Docker Compose for local PostgreSQL; Testcontainers for PostgreSQL integration tests
- User/Role persistence, Spring Security BCrypt and stateless JWT access-token authentication
- Initial Admin Bootstrap (issue #8): environment-driven first ADMIN, atomic and idempotent;
  existing ADMIN always wins, no public registration
- ADMIN/STAFF method authorization (issue #10): @PreAuthorize, independent roles,
  current DB authorities, common 401/403
- User Management API (issue #12): five ADMIN-only operations; DB pagination/status-role
  filters; create ACTIVE STAFF; profile replacement; status lifecycle/self/last-admin guards
- OpenAPI / Swagger for development; versioned REST contract at repository-root api-contract/api.yaml
- Product Management API (issue #14): ADMIN catalog writes, ADMIN/STAFF reads; DB paging,
  status/search filters, approved sorting, stable SKU, positive BigDecimal price and no deletion

- Machine Management API (issue #17): ADMIN registration/configuration/status writes,
  ADMIN/STAFF reads; DB paging/filter/search/sort, INACTIVE registration, stable unique
  code, exact environmental thresholds, read-only lastSeenAt and no hard deletion.

- Machine Slot Management API (issue #18): machine-scoped positions/capacity/status,
  ADMIN writes/ADMIN-STAFF reads, ACTIVE slots under any parent status, immutable
  per-machine codes, DB paging/filter/sort and no inventory/hardware workflows.

- Product Batch Management API (issue #21): ADMIN creates (STAFF only since issue #122 reads), immutable batch
  traceability, authenticated creator, active product, declared quantity and UTC expiry,
  DB pages/product filter; no stock/inventory generation or editing/deletion.

Planned integrations:

- Per-feature business authorization policies (RBAC infrastructure exists; no refresh token)
- MQTT
- QR payment provider
- Application container deployment

---

## 11. Development Strategy

The backend is developed incrementally using GitHub Issues.

Current development order:

```text
Database
   ↓
Backend Foundation
   ↓
User / Role Persistence
   ↓
Authentication
   ↓
Authorization
   ↓
User Management
   ↓
Product
   ↓
Machine / Slot
   ↓
Batch / Inventory
   ↓
Sensor Monitoring
   ↓
Alerts
   ↓
Orders
   ↓
Payment
   ↓
MQTT
   ↓
Dispensing
   ↓
Reports / Dashboard
```

Each stage must be implemented through separate issues.

All schema entities were mapped earlier at the user's explicit request. Later persistence
issues must reuse these mappings and add only their missing repositories/use cases/tests.

---

## 12. Current Milestone

Current milestone:

```text
M1 - Backend Core Foundation
```

Target scope:

- Database/Flyway
- Backend common infrastructure
- User/Role persistence
- Authentication
- ADMIN/STAFF authorization
- User management
- Product management
- Machine management
- Machine slot management
- Product batch management
- Inventory management
- API documentation
- Core integration tests

IoT, payment and dispensing are later milestones.

## 13. Delivered inventory scope — Issue #22

ADMIN/STAFF can load physical boxes, query items/slot summary/history and confirm removal.
This confirms operator work; it does not command hardware. Each new item is assigned to
one existing batch and slot. Real migration inspection required V9 nullable reason/status
snapshots; per-item history shares a load operation UUID, with no aggregate quantity column.
No order/payment/dispense/expiry scheduler is delivered. See docs/inventory-management.md.

## 14. Core integration testing — Issue #24

Reuse existing feature suites and add shared PostgreSQL18 factory/profile/HTTP fixtures,
cross-domain management flow, real SQL-fault rollback, database constraint checks and
overlapping inventory transaction races. Maven Surefire discovers all *Test classes in
clean verify; GitHub Actions workflow uses Java21/Docker and retains test reports.
No new business feature, dependency, API or migration. Remote CI now verified:442tests pass;
a disposable probe fails exactly1intentional test, Maven/job failure and reports upload
confirmed. Probe branch removed, all62issue checklist items checked. See
docs/core-integration-testing.md and CURRENT_TASK.md for actual run links/evidence.

## 15. Order management scope — Issue #27

Machine-bound kiosk API keys (ADMIN issue/rotate/revoke, SHA-256 digest only, one ACTIVE per machine),
kiosk identity and sellable catalog, kiosk order creation with atomic FEFO bowl reservation and
server-side price snapshot, kiosk read/cancel, automatic expiry sweep and read-only ADMIN/STAFF order
list/detail. Migrations V10 (kiosk_credentials) and V11 (orders.expires_at). Orders only move
PENDING_PAYMENT -> CANCELLED; payment, QR, webhooks, PAID/DISPENSING/COMPLETED, dispense commands
and MQTT are later issues. See docs/order-management.md and CURRENT_TASK.md for evidence.

## 16. Payment service scope — Issue #29

Provider-independent payment attempts: PaymentGateway abstraction with one configured gateway (MOCK for development/tests only),
kiosk create-or-reuse QR attempt (no transaction during the provider call, amount from the order, deadline never after the
reservation), PENDING -> FAILED/EXPIRED only, pending attempts expired when an order is cancelled or expires, `currentPayment`
in kiosk order polling, payment summaries in order details, ADMIN payment list/detail, V12 unique (provider, payment_reference).
No real provider, webhook, payment SUCCESS, Order PAID, refund or dispensing. See docs/payment-service.md and CURRENT_TASK.md.

## 17. QR payment provider scope — Issue #31

payOS adapter behind PaymentGateway selected by PAYMENT_PROVIDER=PAYOS (MOCK stays the default): VietQR attempt creation with an HMAC-SHA256 signed request, integer-VND
amount rule (409 for fractional amounts), orderCode as payment_reference, best-effort link cancellation after commit, and webhook signature verifier/parser components.
No webhook endpoint, payment SUCCESS, Order PAID, refund, reconciliation, schema change or new dependency. The manual real-payOS checks stay open until payOS access exists.
See docs/payment-provider.md and CURRENT_TASK.md.

## 18. Payment webhook scope — Issue #33

Verified provider webhooks (payOS and the development MOCK) are the only source of payment SUCCESS and order PAID. Every attempt is logged, processing is idempotent and race-safe,
late, duplicate, mismatched and conflicting payments are recorded for ADMIN review and never auto-resolved, ADMIN can read webhook logs and filter payments that require attention, and the kiosk sees PAID by polling.
No dispense command, inventory SOLD, DISPENSING/COMPLETED, refund, reconciliation, replay or alert exists; PAID orders keep their bowls RESERVED. Real payOS webhook verification stays a manual check.
See docs/payment-webhook.md and CURRENT_TASK.md.

## 19. One bowl per order — Issue #35

Hardware rules: one purchase = one bowl, and a slot (vertical column) can only release its bottom bowl. The kiosk order request
is `{ "productId" }` only (breaking change, the kiosk has not shipped); every new order has one item of quantity 1. The backend reserves
the head (bottom bowl) of a sellable slot, FEFO only between slot heads, at most one RESERVED bowl per slot, and the catalog lists only
products with a sellable head. `app.order.max-total-quantity` and catalog `maxTotalQuantity` are removed. No schema change; historical
multi-line orders stay readable. See docs/order-management.md.
