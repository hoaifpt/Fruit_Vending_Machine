# Backend Architecture

## 1. Architecture Style

The backend uses a modular monolith with feature-based packages.

The project is NOT currently a microservice architecture.

Do not introduce microservices unless the architecture is explicitly changed.

---

## 2. Base Package

Current base package:

```text
com.fruitmachine.backend
```

Current high-level structure:

```text
com.fruitmachine.backend
│
├── alert/
├── audit/
├── auth/
├── common/
├── config/
├── dispense/
├── inventory/
├── machine/
├── mqtt/
├── order/
├── payment/
├── product/
├── security/
├── sensor/
├── user/
│
└── BackendApplication.java
```

Feature packages may add subpackages when required.

Example:

```text
product/
├── controller/
├── dto/
├── entity/
├── repository/
└── service/
```

Do not create unused layers simply for symmetry.

Keep approved package-info.java placeholders. Domain entities and enums live under
<feature>.entity and <feature>.enums, including audit.entity.AuditLog. Shared timestamp/UUID
mapped superclasses live in common.entity. Cross-feature entity associations follow
actual Flyway FKs; this package refactor does not change their ownership or mappings.

---

## 3. Common Packages

### common

Contains reusable application components such as:

```text
common/
├── entity/
├── exception/
├── response/
└── util/
```

Only genuinely shared components belong here.

Do not turn `common` into a dumping ground.

### config

Contains Spring/application configuration.

Examples:

- JPA configuration
- auditing configuration
- application beans
- later MQTT/payment configuration where appropriate

### security

Contains cross-cutting Spring Security infrastructure.

Implemented by issue #6:

- stateless Spring Security configuration; BCrypt AuthenticationManager
- JOSE/Nimbus HS256 JWT service and authentication filter
- UserDetails adapter loading current account/roles through existing repositories
- common JSON authentication entry point / access-denied handler

Issue #10 enables @EnableMethodSecurity in existing SecurityConfig. Reuse the current
CustomUserDetailsService/AuthenticatedUser mapping and current DB roles for every JWT
request, no duplicate filter/role model or implicit ADMIN > STAFF hierarchy. Superseded by
issue #48 (section 23): use-case entry points check a permission with
@PreAuthorize(Permissions.HAS_<CODE>), never hasRole('ADMIN')/hasAnyRole('ADMIN','STAFF');
the kiosk keeps hasRole('KIOSK'); invocation must cross the Spring proxy.
See ../../docs/permission-authorization.md (and ../../docs/admin-staff-authorization.md for history).

### auth

Contains authentication use cases.

Current and future use cases:

- email/password login and access-token creation (issue #6)
- refresh token flow only if explicitly assigned in a later issue (not implemented)

`auth` and `security` are intentionally different:

```text
auth
→ authentication use cases

security
→ security infrastructure
```

---

### user bootstrap (issue #8)

`user/bootstrap/InitialAdminBootstrap` is an ApplicationRunner delegating to a
transactional service, separate from auth/security infrastructure. Typed properties live
in config/properties; AccountCredentialPolicy is reusable for account creation only.
UserRepository performs efficient ADMIN-role existence checks; UserRoleRepository saves
the explicit membership without changing shared-role cascades. BootstrapLockRepository
acquires a PostgreSQL transaction advisory lock on the same JpaTransactionManager
datasource connection; READ_COMMITTED rechecks after the lock. No schema changes.
Existing ADMIN (any status) skips validation and all writes; configuration cannot reset
passwords/reactivate users/promote STAFF. See ../../docs/initial-admin-bootstrap.md.

### user management (issue #12)

UserController uses dedicated strict request DTOs, common ApiResponse and safe UserResponse/
UserPageResponse; UserService owns transactions, credential/role assignment and lifecycle rules.
Existing repositories, JWT and @PreAuthorize ADMIN infrastructure are reused. Actual users
HTTP paths also require ADMIN before MVC validation. Lists page root users in PostgreSQL,
then graph-fetch roles only for page IDs; never paginate a collection fetch. Status/role
filters combine without duplicate roots. Existing extensible role strings remain intact.
AccountCredentialPolicy is shared with bootstrap; safe validation errors are adapted at
each boundary without changing bootstrap provisioning rules. Login/create strip/lowercase
email before validation; passwords remain unchanged. No schema/dependency change.
UserStatusLockRepository reserves FVM advisory transaction operation 2 for status decisions;
READ_COMMITTED reloads actor after locking, prevents concurrent cross-disable, and guards
self/last ACTIVE ADMIN. Profile/status writes use a user row lock to avoid stale updates.
See ../../docs/user-management.md and repository api-contract/api.yaml.

### product management (issue #14)

ProductController -> ProductService -> ProductRepository reuses existing Product entity
and enum (no schema change). Separate strict DTOs reject unknown/immutable fields; service
validation, transactions and ADMIN/STAFF method guards reuse existing infrastructure.
JpaSpecificationExecutor combines status + literal lowercased name/SKU substring matching;
PageRequest and approved Spring Sort provide DB paging plus UUID tie-break, no collection fetch.
Profile/status writes acquire PESSIMISTIC_WRITE to avoid stale cross-field overwrites.
SKU strip/uppercase is stable and immutable; positive BigDecimal has NUMERIC(12,2) bounds,
no silent rounding. Mapper exposes catalog fields only; no batch/inventory/slot workflows.
OpenApiConfig supplies Products examples/headers; versioned api-contract/api.yaml is kept
consistent by ProductManagementDocumentationTest. See ../../docs/product-management.md.

### machine management (issue #17)

MachineController -> MachineService -> MachineRepository reuses existing Machine/MachineStatus
and Flyway V2 without schema/dependency changes. Strict feature DTOs, explicit mapper,
ADMIN writes/ADMIN-STAFF reads, DB page/status/literal code-name-location search and
approved sorting follow existing Product conventions. POST explicitly sets INACTIVE;
code normalized/immutable, lastSeenAt system-managed. BigDecimal thresholds enforce
schema bounds/two decimals and strict minimum < maximum. Configuration/status writes
lock the row and preserve related history; no slots/inventory/telemetry workflows.
Swagger examples/headers and api-contract/api.yaml agree through Machine documentation tests.
See ../../docs/machine-management.md.

### machine slot management (issue #18)

MachineSlotController -> MachineSlotService -> MachineSlotRepository uses existing
MachineRepository for parent validation. Scoped nested lookups enforce both IDs.
MachineSlot/SlotStatus and Flyway unchanged; normalized immutable per-machine code,
positive Integer capacity, explicit ACTIVE registration and independent slot status.
Strict feature DTO deserializers reject integer truncation and enum ordinal coercion
without changing JSON behavior in other features. DB page/status/sort queries, UUID
tie-break, slot row locks and explicit mapper preserve identity/concurrent changes/history.
Parent UUID mapping works before the read-only FK mirror is hydrated on creation.
Existing nested machine HTTP guards and feature method guards enforce ADMIN writes/
ADMIN-STAFF reads. No stock/product/hardware workflow added.
Machine Swagger customization is restricted to its three exact paths; Slot customization
is separate. Contract/doc consistency tests preserve previous Machine operations.
See ../../docs/machine-slot-management.md.

### product batch management (issue #21)

product.batch controller/service/repository/DTO/mapper layers reuse product.entity.ProductBatch
and existing Product/User mappings. No relocation/schema change. ADMIN/STAFF create/read,
strict creator-free request, current AuthenticatedUser creator, normalized immutable code,
positive declared quantity and Clock-based future expiry checks on microsecond UTC instants.
Existing Product PESSIMISTIC_WRITE query serializes active-product checks with deactivation.
Repository fetches only to-one product for database pages/detail, avoiding collection
paging/N+1; approved sorts plus UUID tie-break. No update/delete/inventory/stock workflows.
Separate Swagger customizer and api-contract consistency tests; see ../../docs/product-batch-management.md.

## 4. Layer Responsibilities


Normal request flow:

```text
HTTP Request
     ↓
Controller
     ↓
Service
     ↓
Repository
     ↓
PostgreSQL
```

### Controller

Responsible for:

- HTTP mapping
- request validation
- calling application services
- converting service result into API response

Must not contain domain workflows.

### Service

Responsible for:

- business rules
- state transitions
- transactions
- coordination between repositories
- coordination with integrations

### Repository

Responsible for:

- persistence
- queries

### Entity

Represents persistent domain state mapped to the Flyway schema.

### DTO

Represents API/application boundary data.

JPA entities must not be exposed directly through public REST APIs.

---

## 5. Database Ownership

PostgreSQL schema is managed by Flyway.

```text
Flyway
   ↓
PostgreSQL Schema
   ↑
Hibernate validates
```

Hibernate does not own schema creation.

Configuration:

```yaml
spring:
  jpa:
    hibernate:
      ddl-auto: validate
```

---

## 6. Domain Relationships

High-level domain model:

```text
Users
  │
  └── Roles


Machines
  │
  ├── MachineSlots
  ├── SensorReadings
  ├── MachineEvents
  └── Alerts


Products
  │
  └── ProductBatches
          │
          └── InventoryItems
                    │
                    └── MachineSlot


Orders
  │
  ├── OrderItems
  │       └── OrderItemAllocations -> InventoryItems
  └── Payments


Orders
  │
  └── DispenseCommands
```

Inventory transactions and audit logs provide traceability.

Issue #137: `audit.service.AuditWriter` is the one writer of audit_logs (caller's transaction; actor = authenticated user or null for the
system; request address when there is one; `writeSystem` / `writeAs` for exact control). `AuditActions` lists every action and entity
type, documented in api.yaml as AuditAction / AuditEntityType (AuditActionCode / AuditEntityType enums, kept in step by a test).
`AuditChanges` collects the changed fields of an edit (machines, columns, accounts); nothing changed = no row; `hidden` records only that a field changed.
MediaAudit and ReportAudit delegate to it. The stored client address (audit rows, refresh tokens) is resolved by `ClientIpResolver`: behind Caddy,
X-Forwarded-For is honoured only from trusted proxies (`REPORT_TRUSTED_PROXIES`), otherwise the remote address. Work order and task rows come from `WorkOrderService.record` (one audit row per audited
history event: created, updated, assigned, unassigned, accepted, declined, checked in / out, cancelled, alert linked / unlinked, task
added / updated / deleted / done / skipped / reopened / inspected / result); notes, photos, checklist ticks and overdue reminders are not
audited. Products, batches, restock lines and manual alert handling write their own rows.

---

## 7. Inventory Architecture

Inventory must preserve physical item identity.

```text
Product
    ↓
ProductBatch
    ↓
InventoryItem
    ↓
MachineSlot
```

An `InventoryItem` represents one bowl.

Slot quantity should be derived from inventory state when possible rather than being the sole source of truth.

Saleable inventory requires more than AVAILABLE. Illustrative selection predicate
(reservation must additionally lock/recheck rows and enforce capacity/allocation rules):

```text
item.slot_id = requested_slot
AND item.status = AVAILABLE
AND batch.expires_at > current_instant
AND product.status = ACTIVE
AND slot.status = ACTIVE
AND machine.status = ACTIVE
```

Join batch/product/slot/machine to evaluate those conditions. Stockroom AVAILABLE items
with no slot are not sellable at a machine. Capacity counts physical occupants with
AVAILABLE/RESERVED/EXPIRED/DISPENSE_FAILED, not just sellable items; sold/removed rows
retain their last slot for history but do not occupy capacity. Recheck expiry before
fulfillment; expiration jobs are not the safety boundary.

---

## 8. Order Architecture

Target order lifecycle:

```text
PENDING_PAYMENT
       ↓
      PAID
       ↓
   DISPENSING
       ↓
   COMPLETED
```

Failure/alternative states may include:

```text
CANCELLED
PAYMENT_FAILED
DISPENSE_FAILED
REFUNDED
```

State transitions must be controlled by services.

Clients must not arbitrarily assign order states.

---

## 9. Payment Architecture

Target architecture:

```text
OrderService
     ↓
PaymentService
     ↓
PaymentProvider
       ├── PayOS
       ├── MoMo
       └── VNPay
```

Provider-specific code must not leak throughout the business layer.

Webhook flow:

```text
Provider
   ↓
Webhook Endpoint
   ↓
Verify signature
   ↓
Persist/inspect webhook
   ↓
Resolve Payment
   ↓
Idempotency check
   ↓
Update Payment
   ↓
Update Order
```

---

## 10. MQTT Architecture

MQTT is an integration boundary. Topics, envelope, commands, events, payloads, timings, error codes and broker ACL are
defined only in `api-contract/mqtt-contract.md` (examples in `api-contract/mqtt/examples/`); the wire values live in
`mqtt/contract/` (`MachineChannel`, `MachineCommandType`, `MachineEventType`, `MachineErrorCode`) and
`MqttContractDocumentationTest` keeps code, contract, examples, docs and ACL aligned. Do not hard-code topic or event strings.

Preferred flow:

```text
MQTT message
     ↓
MQTT listener
     ↓
Application Service
     ↓
Business logic
     ↓
Repository
```

Do not implement business workflows directly inside MQTT callbacks.

Transport (issue #59): local development uses plain `tcp://` on 1883; staging uses `ssl://mqtt.<staging-domain>:8883`
(`MqttTlsSocketFactory`, TLS 1.2+, hostname verification, optional PKCS12 truststore for a private CA) and `require-tls`
refuses to start otherwise. Broker setup: `infra/mosquitto/README.md`; connection rules: `api-contract/mqtt-contract.md` §8.1.

Outbound commands (dispense today, maintenance/reset later):

```text
Application Service
     ↓
MachineCommandGateway (MqttMachineGateway)
     ↓
Broker: vending/{machineCode}/commands
     ↓
Machine (broker account = machine code, ACL per machine)
```

---

## 11. Dispense Architecture

Target flow:

```text
Verified Payment
      ↓
Order PAID
      ↓
Create DispenseCommand
      ↓
Backend exposes authorized commandId/slot to owning kiosk
      ↓
Kiosk sends DISPENSE <commandId> <slot=A2> over Serial/USB
      ↓
Machine attempts dispense
      ↓
ESP32 reports result to kiosk with the same commandId
      ↓
Kiosk reports correlated result to backend
      ↓
Backend verifies command
      ↓
Update command/order/inventory
```

Command processing must tolerate duplicate Serial results and duplicate kiosk reports.
PAID is a backend-confirmed state, not a client-created authorization. Backend owns
command creation and slot/item selection. Authenticate kiosk, verify owning machine,
payment, allocation and legal state before applying a result in a transaction.

For multi-item orders, success marks the corresponding allocation DISPENSED and item
SOLD with history; Order becomes COMPLETED only when all required commands succeeded.
Pending fulfillment uses DISPENSING. Do not automatically retry ambiguous outcomes
after timeout/disconnect: reconcile to avoid dispensing a second bowl.

A command must be uniquely identifiable.

---

## 12. Transactions

Use service-layer transaction boundaries.

Example:

```java
@Transactional
public void reserveInventory(...) {
}
```

A transaction should protect logically atomic database operations.

Do not hold database transactions open while waiting for:

- payment providers
- MQTT responses
- ESP32
- long-running external operations

External asynchronous workflows should use persisted states.

---

## 13. External System Trust Boundaries

The backend must treat the following as untrusted inputs:

- Web requests
- Touchscreen requests
- ESP32 messages
- MQTT messages
- Payment webhooks until verified

Validate external data before changing business state.

---

## 14. Deletion Strategy

Historical data must be preserved.

Prefer disabling/deactivation for:

- users
- products
- machines

Avoid cascading deletion into:

- orders
- payments
- inventory transactions
- audit logs
- dispense history

---

## 15. Future Scalability

The current architecture is intentionally a modular monolith.

Do not prematurely split modules into services.

Module boundaries should remain clean enough that extraction is possible later if actually required.

## 16. Inventory Management — Issue #22

inventory owns controller/dto/service/repository/mapper and reuses existing entities.
All eight management operations require ADMIN or STAFF at HTTP and service boundaries.
Load/remove and per-item immutable history commit atomically. Product/Batch/Machine/Slot
locks serialize capacity, batch quantity and configuration changes; removal uses Slot/Item.
Database specifications/page wrappers and to-one entity graphs avoid collection paging/N+1.
Slot summary derives occupancy, expiry, availability and sellability without stock counters.
Only forward-only V9 extends history with reason/status snapshots after real schema audit.
Orders/reservations/payments/dispense/schedulers are future scope. API details and local
Swagger setup: [inventory-management.md](../../docs/inventory-management.md).

## 17. Core integration testing — Issue #24

Test-only support/TestPostgres centralizes disposable PostgreSQL18 configuration for
existing suites. AbstractCoreIntegrationTest provides profile test, dynamic DB/JWT and
MockMvc; TestDataFactory establishes unique roots through existing HTTP controllers.
Core tests cover cross-domain flow, actual SQL faults/rollback, observed overlapping
transactions and DB constraints. Contexts/containers dispose after class; append-only
history is isolated by unique fixtures rather than erased between methods. Existing
feature tests remain regression coverage, all discovered by Surefire *Test in clean verify.
CI workflow uses Java21/Docker and publishes reports even on failure. No production API,
mapping/migration/dependency change. See ../../docs/core-integration-testing.md.

## 18. Order management and kiosk authentication — Issue #27

Kiosks authenticate with a machine-bound key in the dedicated `X-Kiosk-Key` header, never with a
user JWT and never through a fake user/role. `security.kiosk.KioskAuthenticationFilter` runs only for
`/api/v1/kiosk/**` after the JWT filter, calls `KioskCredentialService.authenticate` (prefix lookup,
SHA-256 digest, constant-time compare, ACTIVE only) and sets an `AuthenticatedKiosk` principal with
ROLE_KIOSK; every failure is a uniform 401 and the machine always comes from the credential.
SecurityConfig registers `/api/v1/kiosk/**` -> KIOSK and `/api/v1/machines/*/kiosk-credentials/**` ->
ADMIN before the broader machine rules, `GET /api/v1/orders/**` -> ADMIN/STAFF and denies every
other orders method. User JWT on kiosk paths is 403; kiosk key on management paths is 401.

`machine.kiosk` owns credential entity/repository/service/controllers (ADMIN issue/rotate, list,
revoke) and kiosk identity. `inventory` owns the catalog (one grouped query). `order` owns
OrderController (read-only management), KioskOrderController, OrderService (create/read/cancel/list),
OrderReservationService (slot-head selection since #35, RESERVE and RETURN side effects),
OrderExpiryService (own transaction per order, lock-then-recheck, injected Clock),
OrderExpiryScheduler (trigger only, `app.order.expiry-sweep.enabled`) and OrderCodeGenerator.
Typed `app.order.*` properties fail startup when invalid. Only PENDING_PAYMENT and CANCELLED are
produced; payment, QR, webhooks, PAID and dispensing remain future issues. See
[order-management.md](../../docs/order-management.md).

## 19. Payment service — Issue #29

`payment.gateway.PaymentGateway` is the only provider boundary (provider code, new reference, create payment); webhook
verification is added by the webhook issue. `PaymentGatewayRegistry` resolves the single gateway named by
`app.payment.provider` and refuses an unknown code or MOCK under the prod profile. `MockPaymentGateway` never calls a network
and never marks anything paid. `PaymentService` orchestrates attempt creation without a transaction and calls the transactional
steps of `PaymentAttemptTransactions` through the Spring proxy; the provider call runs on its own thread with `provider-timeout`
and is refused if an ambient transaction exists. `PaymentService.expirePendingPayments` is called by the order release workflow
(kiosk cancel and expiry sweep) after the order lock, giving the order Order -> Payment -> InventoryItem. `KioskPaymentController`
creates or reuses an attempt; `PaymentController` is ADMIN read-only; kiosk polling (`currentPayment`) and order details
(`payments[]`) extend the #27 DTOs. `PaymentProviderException` maps to a generic 502 in GlobalExceptionHandler. Payment SUCCESS,
Order PAID, webhooks and real providers remain future issues. See [payment-service.md](../../docs/payment-service.md).

## 20. payOS provider adapter — Issue #31

`PayOsPaymentGateway` implements `PaymentGateway` in `payment.gateway.payos` and is the only place that knows payOS. The interface gained
`supportsAmount` (integer VND only for payOS; checked in attempt step 1, unsupported amounts return 409 before any attempt exists),
`cancelPayment` (default no-op) and `validateConfiguration` (called by `PaymentGatewayRegistry` for the active gateway only, so MOCK needs no payOS secrets and
a PAYOS start with missing values fails naming properties, never values). `PayOsClient` uses Spring `RestClient` with per-call timeouts, never logs bodies and maps every failure to a
sanitized `PaymentProviderException`. `PayOsSignature` holds the HMAC-SHA256 helpers; `PayOsWebhookVerifier` and `PayOsWebhookParser` are provider components without an endpoint.
`PaymentService.expirePendingPayments` and attempt replacement publish `PaymentExpiredEvent`; `PaymentCancellations` (`@TransactionalEventListener(AFTER_COMMIT)`)
calls the active gateway only for attempts of that provider, swallows failures with a WARN naming the reference, and is also called directly when attempt creation finds its attempt superseded.
No business service references payOS classes. See [payment-provider.md](../../docs/payment-provider.md).

## 21. Payment webhook handling — Issue #33

`PaymentGateway.verifyWebhook(rawBody, headers)` returns a `WebhookVerificationResult` (verified flag, event type, untrusted reference hint and signature for the log, and a `VerifiedPaymentEvent` only when verified and actionable);
`webhookAcknowledgement()` supplies the provider body. PAYOS delegates to `PayOsWebhookVerifier` and `PayOsWebhookParser`; MOCK verifies `X-Mock-Signature` (HMAC-SHA256 of the raw body under
`app.payment.mock.webhook-secret`, blank secret never verifies). `PaymentWebhookController` is the only public endpoint (`POST /api/v1/webhooks/payments/{provider}`, permitAll for exactly that path), reads the
raw body (64 KB, JSON only) and maps results; `PaymentWebhookService` orchestrates verify, log, process without a transaction of its own; `PaymentWebhookLogWriter` persists the attempt with REQUIRES_NEW;
`PaymentConfirmationService` is the single place that produces payment SUCCESS and order PAID (one transaction, Order then Payment locks, idempotent, amounts compared with compareTo);
`PaymentAnomalyRecorder` writes audit_logs rows (joins the transaction, or its own for a rolled-back unique violation); `PaymentWebhookLogService` and `PaymentWebhookLogController` are the ADMIN read APIs
and `requiresAttention` is a derived filter on payments. Business services never reference provider classes. Tests never read the developer .env (see CODING_RULES). See [payment-webhook.md](../../docs/payment-webhook.md).

## 22. Saleable inventory = sellable slot head — Issue #35

Saleable inventory is the sellable head of a slot, not any AVAILABLE bowl: the head is the physically present bowl
(AVAILABLE, RESERVED, EXPIRED, DISPENSE_FAILED) with the earliest loaded_at (tie-break id), and only an AVAILABLE head whose batch outlives
the hold deadline, of an ACTIVE product in an ACTIVE slot of an ACTIVE machine, can be reserved. Hence at most one RESERVED bowl per slot.
`OrderService.createOrder` takes one productId; `OrderReservationService.selectHead` locks candidate slots (FOR UPDATE, id order), recomputes
heads in SQL (`InventoryItemRepository.findSellableHeadId`, DISTINCT ON) and locks the chosen head. `KioskCatalogService` uses one aggregate
SQL with the same head rule. `InventoryService.getInventorySummary` adds headStatus/headExpired under REPEATABLE READ. Release is unchanged.

## 23. Permission-based authorization — Issue #48

Roles are sets of permissions (V13 `permissions`, `role_permissions`; entities `user.entity.Permission`, `RolePermission`,
`Role.permissionGrants`/`getPermissions()`). `CustomUserDetailsService` builds authorities = `ROLE_<name>` + permission codes from one
entity-graph query on every JWT request (no cache, so a change applies on the next request); the JWT `roles` claim keeps `ROLE_*` only.
Every protected management endpoint checks one permission at both levels, which must name the same code:
`SecurityConfig` URL rules (`hasAuthority`, GET = read permission, other methods = write permission of the path, so 403 precedes
request validation) and `@PreAuthorize(Permissions.HAS_<CODE>)` on controller and service methods (constants in
`security.permission.Permissions`, so typos fail compilation). The kiosk keeps `hasRole('KIOSK')`; login and the provider webhook stay public.
Role permissions are fixed by migrations (issue #104, V34): ADMIN holds every permission, STAFF a field set; there is no editing API.
`GET /api/v1/auth/me` (`AuthService.me`, any signed-in user) returns profile, roles and permissions from the database. `ColumnOperationGuard`
lets the assignee or a WORK_ORDER_MANAGE holder operate columns under an IN_PROGRESS work order. Swagger adds `x-required-permission` to each operation from the handler's
@PreAuthorize (OpenApiConfig). Adding a permission later: migration (permission + role_permissions rows, always ADMIN, fixed UUIDs), constant,
URL rule + @PreAuthorize, extend the authorization tests.

## 24. Notifications — Issue #106

Every producer (alerts, work orders, maintenance commands and plans, customer reports, refunds, dispense) goes through
`notification.service.NotificationPublisher` with a `NotificationRequest`: type, text, recipients (users and / or holders of a permission,
ACTIVE only), target, optional dedupe key and the actor, who is never told of their own action.
- `publish` is called inside the source transaction: it writes after the commit in a transaction of its own; nothing on rollback, and a
  failure is logged only. `write` is for AFTER_COMMIT listeners that already run in their own REQUIRES_NEW transaction.
- `RefundCandidateNotifier` listens to `DispenseFailedEvent` and `RefundCandidateCheckEvent` (late / duplicate payment, customer report,
  order completed) and asks `RefundQueryService` for the order's candidates, so the list and the notifications follow the same rules.
- `NotificationPaths` computes `actionPath` on every read for the reader's role: WORK_ORDER_MANAGE → `/admin/tickets/...` and the other
  Admin pages, anyone else → `/admin/my-work/...` or null.
- A new type: add it to `NotificationType`, publish it; a new target type also needs the CHECK and a case in `NotificationPaths`.

## 25. Work order check-in / check-out — Issue #109

- `CheckInOutService` (evidence package) owns the multipart part: it decodes the photo before any lock, then calls `WorkOrderService.checkIn` /
  `checkOut` in its transaction. The photo is stored by a callback after every check passed, so a refused request stores nothing.
- Lock order: machine command advisory lock, Machine row, Alert rows (by id), WorkOrder row.
- Check-in stops an ACTIVE machine (`MachineService.enterMaintenanceBySystem`) for every type. `WorkOrderService.finish` is the one place with
  the effects of finished work: alerts resolved, typed summaries, the machine back to ACTIVE (`activateBySystem`) unless another work order of
  it is IN_PROGRESS or a column / refill gate is open, then `WorkOrderCompletedEvent`.
- Check-in stops an ACTIVE machine for every type (2026-12-25): the `stopMachine` choice of issue #124 and STOP_MACHINE_REQUIRED are gone.
  The CHECKED_IN event keeps `machineStopped` and `machineStatus`; older rows still carry `stopMachine`.
- Issue #132: only the assignee executes a work order (`WorkOrderAccess.requireAssignee`): accept, decline, check-in / out, photos, checklist ticks,
  task done / skip / reopen / inspection / result, restock loads, column commands, reconcile while IN_PROGRESS, removal by hand. A caller with
  WORK_ORDER_READ_ALL who is not the assignee gets 403 NOT_ASSIGNEE (`ForbiddenException`), anyone else 404. A manager takes the work first
  (`selfAssign: true` on creation, or assign; IN_PROGRESS is kept). Notes stay open to WORK_ORDER_MANAGE holders (management action).
- `WorkLogService` / `WorkLogQueries` build `GET /work-orders/{id}/work-log` from the existing tables; nothing is stored for it.
- A status that means "unfinished" belongs in `WorkOrderStatus.UNFINISHED` and in the native SQL lists.

## 26. Low-stock thresholds and suggestions — Issue #110

- `inventory.service.ThresholdResolver` is the only place that decides the effective threshold and refill target. Aggregate queries (health check,
  dashboard, stock map, restock suggestions) select the configured values in their own statement and resolve them there: no query per slot.
- `RestockSuggestionService.compute` is the one calculation of what to load (action, quantity, batch by first expiry first out). The health check
  calls it once per machine, only when a slot is low, and stores the result in the LOW_STOCK alert (`alerts.details` and the text).
- A LOW_STOCK alert notifies the ALERT_NOTIFY holders (`/admin/tickets/new?machineId=..&from=low-stock&alertId=..`; the form reads
  `GET /alerts/{id}` → `details`) and the assignee of every unfinished RESTOCK work order of the machine (opens that work order).

## 27. Report link of an order — Issue #113

- `OrderReportLinks` resolves the public token (404 unknown, 410 `GoneException` after 7 days). Both public forms end in one private
  `PublicReportService.submit`; only the source of machine, order and verdict differs.
- Submissions of one order are serialised by a transaction advisory lock (class "FVR", order id), then the open parent row is locked; a decision or a
  refund locks the same row first and reads the follow-ups afterwards, so none is missed.
- Admin actions work on the parent only (409 REPORT_IS_FOLLOW_UP) and apply to its follow-ups. Lists, counts and work orders show parents.
- Rate limits: the order link counts against the machine of the order (same key as the machine link).
- The audit row CUSTOMER_REPORT_FOLLOW_UP has no user and no address: the raw IP of a customer is never stored.

## 28. Refund forms, bank details and batch recall — Issue #114

- `ReportType` knows its `ReportForm`; `PublicReportService` validates both forms in one place and names every wrong field at once.
- Bank details: encrypted before the entity is saved; `ReportBankCipher.view` is the only way out (masked unless the caller holds PAYMENT_REFUND in the
  detail of a report or of one refund candidate). The request and response records hide them in `toString`.
- `ReportActionService.confirmRefund` goes through `RefundService` (order locked before reports), which closes the open reports of the order.
  It does not lock the report first; a decision made meanwhile rolls the refund back.
- `checkBatch` blocks the batch (`ProductBatchService.blockSale`) and creates one MAINTENANCE work order per machine with REMOVE tasks (BATCH_BLOCKED).
  Loading and blocking both lock the batch row. A bowl reserved before the block is still delivered.
- BATCH_SPOILAGE_SUSPECTED: at least 2 orders with SPOILED_FRUIT reports (not rejected) about a batch within 24 hours, once per batch and 24
  hours, written in the submission's transaction under an advisory lock. Nothing is blocked automatically.

## 29. A jammed bowl is never handed over — Issues #116, #208

- Issue #208 removed the hand-over of issue #116: no API call completes a failed order by hand. A jammed bowl is discarded (REMOVED) or put back
  for sale (AVAILABLE, RETURN JAM_CLEARED); in both cases the order stays DISPENSE_FAILED and waits for its refund.
- Old data stays readable: `orders.delivered_manually*` (also for the Staff who did it), `maintenance_commands.handed_to_order_id`, SALE rows with reason
  HANDED_OVER in the work log, ReportResolution.DELIVERED_MANUALLY. Nothing writes them any more.
- A command stored with `handed_to_order_id` is an ordinary removal of its `removed_count` 1; a retry of its Idempotency-Key is 409.
- `InventorySettingsService.update` announces INVENTORY without id and machine: every stock screen follows the default low-stock threshold.

## Six column controls (issue #118)

- `MaintenanceOperation` names the gates it moves (`lower()`, `upper()`, `opens()`, `closes()`). `MaintenanceCommandService` checks and stores what the person entered
  with a close; `MaintenanceEffectApplier` books it once, on COMPLETED or reconciled DONE. Opens only set flags. The sensor only sets `count_mismatch`.
- `machine/service/Gates` is the one check for "gates open" (slot and machine activation, check-out, reactivation); check-out adds HEAD_NOT_READY in the same 409.
  Catalog, reservation and dispatch refuse while any gate of the machine is open; the catalog and the head lookup also skip `head_ready = false`.
- Loads of CLOSE_UPPER: `restock/service/RestockLoads` checks them at the request without locks and what stock can hold again at the effect. Refused at the effect:
  nothing is booked, NEEDS_RECONCILIATION. Effect lock order: machine command lock, command, Order, Product, Batch, Slot, InventoryItems, RestockLine.
- The order of the bowls in a column always comes from `findHeadCandidates` (database order), never from comparing UUIDs in Java.
- `TaskScope`: openings need a task (or a restock line), closes never; FEED_ONE is also free while the selling position is empty.
- `FirmwareVersion`: column controls from 0.5.0; the upper gate from 0.4.0. Issue #128: the loads endpoint works on every firmware again (USE_CLOSE_UPPER removed); CLOSE_UPPER with loads still works.

## Realtime channel (issues #183, #185, #187, #189)

- `realtime/`: native WebSocket `/ws/v1/realtime`, contract in api-contract/realtime.md. It announces topic + id after the commit, never data. All beans exist only with
  `REALTIME_ENABLED=true`; without them the events have no listener.
- A service that changes an order, payment, refund candidate, alert or notification publishes `DataChangedEvent` in the transaction of the change (one place per change).
  `OrderTransitions` / `PaymentTransitions` are static: their callers publish. `UserSessionsEndedEvent` closes the connections of a user.
- Never use `@EnableWebSocket`: it declares a null TaskScheduler bean and Spring Boot then drops the scheduler of the @Scheduled jobs and of MaintenanceCommandDispatcher.
  The endpoint is mapped by hand in `RealtimeConfig`; the channel's threads (`RealtimeWorkers`) are not Executor / TaskScheduler beans.
- `AccessTokenAuthenticator` is the one access token check, for `JwtAuthenticationFilter` and the channel.
- An AUTH checks the account again when any session was ended while it ran (`RealtimeSessions.endings`), so a lock cannot slip between reading and binding.
- Receivers (#185): by permission (`RealtimeTopic.detailFor`) or named by the event (`DataChangedEvent.to`), two audiences that a full queue never merges. Staff gets
  INVENTORY as TOPIC_ONLY (no id, no machineId, one message per 5 s). No scope query runs on the channel's threads. machineId is not part of the coalescing key:
  never publish a topic with id = null and a machineId.
- WORK_ORDER goes through `WorkOrderChanges` (called by `WorkOrderService.record`, `TaskProgress`, `RestockPlanningService`); a change that writes no history row must
  call it itself. An ordinary heartbeat publishes nothing: `MachinePresenceService` compares old and new values in its UPDATE.
- Kiosks (#187): `RealtimeConnection.Identity` is `User` or `Kiosk(credentialId, machineId)`. A kiosk gets only `RealtimeTopic.forKiosks()` and only its own machineId,
  or messages without id and machineId. An ORDER event must therefore always carry the machineId.
- CATALOG is derived from INVENTORY and MACHINE in `RealtimeEventListener`; services never publish it for a machine. Published directly (id = null) only by
  `ProductService` and `PricingSettingsService`. Anything new that changes GET /kiosk/catalog must publish INVENTORY, MACHINE or CATALOG.
- `KioskCredentialRevokedEvent` is published in `KioskCredentialService.markRevoked` and closes the connections of the key.
- USER, PRODUCT, BATCH, MAINTENANCE_PLAN (#189) carry the id and never a machineId. AUDIT_LOG and WEBHOOK_LOG are TOPIC_ONLY for everybody and always published without id.
- `AuditWriter` is @Transactional as a class: a caller without a transaction (MqttAccountService) gets one for the row, otherwise its realtime event would be dropped.
  `clientIp()` is SUPPORTS, so reading the address opens no database connection.

## Machine columns (issues #191, #195)

- `machine/enums/SlotColumn` is the one place that knows the columns: one letter A to Z in hardware order without gaps (= slot code = the firmware's columnCode), at
  most 26, two supported by default. `POST /machines` (`slotCount`, `slotCapacity`) and `POST .../slots` take the codes from it; the latter locks the machine row.
- `machines.column_count` (V57) is what the machine reported (`columnCount` in heartbeat / status ONLINE; null = not reported = 2). `Machine.supports(code)` is the only
  check. Unsupported columns are created INACTIVE and cannot be activated (COLUMN_NOT_SUPPORTED); everything that sells or restocks already skips INACTIVE columns.
- `MachinePresenceService` stores a changed count and sets ACTIVE columns beyond it INACTIVE in the same transaction (audit MACHINE_COLUMNS_DEACTIVATED_AUTO). Lock order:
  machine, then slots by id; activation takes the machine's shared lock first, so the two cannot cross.
- More columns need new firmware only, no backend change.

## One product per column (issue #193)

- `InventoryLoader.otherProduct` is the one rule "the column holds bowls of another product", used by every load and by `RestockPlanningService.requireOneProduct`.
  `InventoryLoader.problem` returns a `Problem` (code, params, message); throw its `exception()` so the params are not lost.
- Planning accepts another product only when the work order has an OPEN or DONE EMPTY_COLUMN task for the column, and never two products for one column.
  Loading remains the final check: a skipped or deleted emptying is found there.

## Issue #197

- Allocations: RELEASED = the bowl sells again, REMOVED = thrown away. Whatever sets a bowl REMOVED must call `OrderItemAllocationRepository.removeLiveOf`.
- `AlertAcknowledger` is the one place an alert becomes ACKNOWLEDGED (by hand, from an assigned work order, or by linking to one). Lock order: alerts, then the work order.
- `WorkOrderService.cancelNotStarted` cancels the work order of a rejected report. Lock order: work order, then report (as a refund with workOrderId).
- One image limit: `ImageProcessor.MAX_INPUT_BYTES`, checked in `MediaService.prepare`. The multipart limits only bound the request (55 MB): a lower per-file limit
  there would answer 413 without the limit.

## Login sessions (issues #200, #202)

- An account has one session, whatever its role: every login ends the others (`AuthService.endOtherSessions`).
- A session is a refresh token family. It is ended when any of its tokens is revoked for a reason other than SUPERSEDED (`RefreshTokenRepository.endReasons`): always
  ask about the family, never about one row, because a refresh running at that moment can leave a token that is not revoked.
- `AccessTokenAuthenticator` reads it on every request (claim `sid`, partial index of V59, no cache). SIGNED_IN_ELSEWHERE is the only reason told: SESSION_REPLACED.
- Lock order: user row (FOR NO KEY UPDATE, so refreshes can insert), then token rows oldest first, as a refresh does (token, then its successor).
- `SessionsReplacedEvent` closes the connections of the ended sessions; `UserSessionsEndedEvent` those of the whole user. A logout closes no connection.
