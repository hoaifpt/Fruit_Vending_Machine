# Backend Coding Rules

These rules are mandatory for developers and AI coding agents.

---

## 1. Priorities

Prioritize:

1. Correctness
2. Data integrity
3. Readability
4. Maintainability
5. Security
6. Testability
7. Simplicity

Do not over-engineer.

Follow existing conventions before introducing new patterns.

---

## 2. Java

Use Java 21.

Use clear, descriptive names.

Java naming:

```text
ClassName
methodName
variableName
CONSTANT_NAME
```

Avoid unclear abbreviations.

---

## 3. Package Organization

Use feature-based packages.

Example:

```text
user/
├── controller/
├── dto/
├── entity/
├── repository/
└── service/
```

Do not move all controllers/services/repositories into global layer packages.

Keep the approved feature placeholders (`package-info.java`) from the foundation.
They document boundaries; they do not authorize implementation of future issues.
Do not create unused controllers/services/repositories merely to fill those packages.

---

## 4. Dependency Injection

Use constructor injection.

Preferred:

```java
@Service
@RequiredArgsConstructor
public class ProductService {

    private final ProductRepository productRepository;
}
```

Avoid field injection:

```java
@Autowired
private ProductRepository productRepository;
```

---

## 5. Controllers

Controllers should:

- receive requests
- validate input
- call services
- return responses

Controllers must not:

- call repositories directly
- contain complex business logic
- implement transactions
- contain SQL/query logic

---

## 6. Services

Services contain:

- business rules
- state transitions
- transaction boundaries
- coordination between repositories/integrations

Use:

```java
@Transactional
```

only where a real transaction boundary exists.

For read-only operations, use when appropriate:

```java
@Transactional(readOnly = true)
```

Do not keep a database transaction open while waiting for external services or MQTT responses.

---

## 7. Repositories

Use Spring Data JPA repositories.

Example:

```java
public interface UserRepository
        extends JpaRepository<User, UUID> {
}
```

Use derived queries for simple operations.

Example:

```java
Optional<User> findByEmail(String email);
boolean existsByEmail(String email);
```

Use JPQL/native SQL only when necessary.

Repositories must not implement business workflows.

---

## 8. JPA Entities

Use explicit entity/table mappings.

Example:

```java
@Entity
@Table(name = "users")
public class User {
}
```

Entity mappings must match Flyway.

Do not expose entities directly from REST controllers.

Do not use Lombok `@Data` blindly on entities.

Prefer:

```java
@Getter
@Setter
@NoArgsConstructor
```

Use builders/constructors deliberately.

Do not include lazy/bidirectional relationships blindly in:

```text
toString()
equals()
hashCode()
```

Avoid recursive entity serialization.

---

## 9. Relationships

Do not use:

```java
CascadeType.ALL
```

without explicit lifecycle justification.

Shared entities such as `Role` must not be accidentally deleted through another entity.

Choose fetch strategy deliberately.

Do not use `EAGER` everywhere.

Use explicit fetch queries/entity graphs when a use case requires relationships.

Avoid N+1 queries.

---

## 10. IDs

Business entity IDs use UUID when defined by the database.

Use the generation strategy established by the schema/project.

Do not change primary key types without a migration/design decision.

High-volume technical tables may use BIGINT according to Flyway.

---

## 11. Date and Time

For PostgreSQL:

```text
TIMESTAMPTZ
```

use:

```java
Instant
```

Use Instant for persisted absolute event/audit/payment/expiration timestamps and UTC
ISO-8601 API timestamps. PostgreSQL TIMESTAMPTZ preserves an instant, not the original
offset or region. Keep JDBC/JVM configuration in UTC and round database-bound values
to microsecond precision where deterministic round trips are required.

Use OffsetDateTime at an integration boundary when an external contract requires an
offset, then normalize to Instant for persistence. Use ZoneId/ZonedDateTime for local
display or future region-based scheduling. Preserving an original zone requires an
explicit model/schema decision; changing Java types does not preserve it in TIMESTAMPTZ.

See [PostgreSQL date/time storage](https://www.postgresql.org/docs/18/datatype-datetime.html).

Avoid `java.util.Date`.

Avoid `LocalDateTime` for absolute timestamps backed by TIMESTAMPTZ.

For time-sensitive business logic that requires deterministic tests, consider injecting:

```java
Clock
```

instead of scattering direct system time calls.

---

## 12. Money

Use:

```java
BigDecimal
```

for money.

Never use:

```java
float
double
```

for prices/payment amounts.

Use explicit rounding rules when rounding is necessary.

Do not compare BigDecimal using `==`.

---

## 13. Enums

Persist application enums using:

```java
@Enumerated(EnumType.STRING)
```

Never use:

```java
EnumType.ORDINAL
```

Java enum values must match database CHECK values.

Do not introduce PostgreSQL ENUM without an explicit architecture/database decision.

---

## 14. DTOs

Use DTOs at API boundaries.

Examples:

```text
CreateProductRequest
UpdateProductRequest
ProductResponse
```

Simple immutable DTOs may use Java records.

Example:

```java
public record CreateProductRequest(
    @NotBlank String sku,
    @NotBlank String name,
    @Positive BigDecimal price
) {}
```

Do not add JPA annotations to DTOs.

---

## 15. Validation

Use Jakarta Validation.

Examples:

```java
@NotNull
@NotBlank
@Email
@Positive
@PositiveOrZero
@Size
```

Frontend validation is not sufficient.

Database constraints remain the final protection for critical integrity rules such as uniqueness and foreign keys.

---

## 16. API Paths

Base API path:

```text
/api/v1
```

Prefer REST resource naming.

Good:

```text
GET    /api/v1/products
POST   /api/v1/products
GET    /api/v1/products/{id}
PUT    /api/v1/products/{id}
```

Avoid:

```text
/getProducts
/createProduct
/deleteProductById
```

unless an action cannot reasonably be represented as a resource operation.

---

## 17. HTTP Status Codes

Use appropriate status codes.

```text
200 OK
201 Created
204 No Content

400 Bad Request
401 Unauthorized
403 Forbidden
404 Not Found
409 Conflict

500 Internal Server Error
```

Do not return `200 OK` for all outcomes.

---

## 18. Error Handling

Use centralized exception handling with:

```java
@RestControllerAdvice
```

Use project exceptions such as:

```text
ResourceNotFoundException
BadRequestException
ConflictException
```

Do not expose:

- stack traces
- SQL errors
- credentials
- secrets
- internal implementation details

to API clients.

Issue #147: every error response carries a stable `code` (enum `common.error.ErrorCode`), optional `params` and `fieldErrors` as a list of
`{field, code, params?, message}`. Rules for new errors:

- Prefer an explicit code: `new ConflictException(ErrorCode.X, Map.of("slotCode", code), "X: english message")`; a message prefix `X: ` also
  works, but `X` must be in ErrorCode (tests run with `app.errors.strict-codes=true`: an undocumented prefix becomes a 500).
- A new code goes into ErrorCode with a one-line English description; renaming or removing one is a breaking change for the frontend.
- Params carry the numbers and names of the sentence only, never secrets, tokens, other users' emails or constraint names.
- `message` stays English; the frontend translates by code.

---

## 19. API Responses

Use the common response/error conventions established by the project.

Do not create a different response wrapper for every feature.

Do not over-engineer response wrappers.

---

## 20. Null and Optional

Use `Optional<T>` primarily for return values where absence is expected.

Example:

```java
Optional<User> findByEmail(String email);
```

Avoid Optional as:

- JPA entity fields
- DTO fields
- method parameters

unless there is a specific justified use case.

---

## 21. Logging

Use SLF4J.

Do not use:

```java
System.out.println()
```

for application logging.

Use appropriate levels:

```text
DEBUG
INFO
WARN
ERROR
```

Never log:

- plaintext passwords
- password hashes
- JWT secrets
- access tokens
- database passwords
- payment secrets
- MQTT passwords
- private keys
- kiosk keys (fvk_...) and kiosk pairing codes (issue #78; log the key prefix at most)

Avoid logging sensitive payment payloads unnecessarily.

---

## 22. Secrets

Never hardcode credentials.

Use configuration/environment variables.

Examples:

```text
DB_USER
DB_PASSWORD
JWT_SECRET
MQTT_USERNAME
MQTT_PASSWORD
MQTT_TRUSTSTORE_PASSWORD
PAYMENT_API_KEY
```

Real `.env` files and secret local configuration must not be committed.

Provide `.env.example` where useful.

Use the existing local `.env` mechanism for database and application connection settings;
do not require repeated manual credential entry or introduce competing configuration.
Document which launcher loads `.env`; do not assume every IDE, JVM or database client
automatically reads it. Keep `.env.example` synchronized using placeholders only.
Never print real `.env` contents or copy credentials into guidance/API documentation.

---

## 23. Passwords

Never store plaintext passwords.

Password hashing will use the project security configuration.

Do not invent custom password encryption/hashing algorithms.

---

## 24. Payment Safety

Never trust payment success received from:

- browser
- touchscreen
- ESP32

Only verified backend/provider processing may transition payment/order state accordingly.

Payment webhook handlers must be designed for duplicate delivery.

Backend creates/authorizes a persisted dispense command after payment verification.
Kiosk relays that command over Serial/USB to ESP32 and reports the correlated result.
Receiving PAID is not permission for kiosk to invent a command or change its slot.
Validate kiosk identity, machine ownership and command state; duplicate success must
not sell inventory twice. Unknown/time-out results require reconciliation, not blind retry.

---

## 25. MQTT Safety

Validate MQTT payloads.

Do not put full business workflows inside MQTT callbacks.

MQTT listeners should delegate to services.

Duplicate/malformed MQTT messages must not corrupt application state.

MQTT transport security (issue #59): staging uses `ssl://` with `MQTT_REQUIRE_TLS=true`; never disable hostname verification,
never trust all certificates, never log broker passwords, truststore passwords, private keys or full connect options.
`MqttProperties.toString()` masks secrets; keep it that way when adding fields. Broker private keys live only on the broker host
(`/etc/fruit-mqtt/certs`); only clearly marked test material (`src/test/resources/mqtt-tls`) may contain keys in Git.

---

## 26. Inventory Safety

Do not bypass inventory state rules.

Each InventoryItem represents one physical bowl.

Expired inventory must not be reserved or sold.

Inventory state changes must preserve required history.

---

## 27. State Transitions

Do not allow arbitrary status changes.

Example:

An Order should not be able to move directly from:

```text
COMPLETED
```

back to:

```text
PENDING_PAYMENT
```

without an explicitly designed workflow.

State transition rules belong in services.

---

## 28. Comments

Comments should explain WHY, not repeat WHAT the code does.

Bad:

```java
// Find user
User user = repository.findById(id);
```

Useful comments describe:

- non-obvious business rules
- technical constraints
- interoperability requirements
- workarounds

Prefer readable code over excessive comments.

---

## 29. Method Design

Keep methods focused.

Avoid giant methods/services.

Extract logic when doing so improves:

- readability
- reuse
- testability

Do not create unnecessary abstractions merely to reduce line count.

---

## 30. Testing

Use appropriate testing tools:

- JUnit 5
- Spring Boot Test
- Spring Data JPA Test
- Mockito

Tests should cover:

- happy path
- validation
- important failures
- important business rules

Test behavior, not implementation details.

Do not disable failing tests merely to make CI pass.

### Mandatory Regression Testing

After any change to software behavior or its runtime environment, run regression tests
to ensure previously working features still work. This applies to bug fixes, new
features, performance optimizations, refactoring, dependency upgrades and changes to
Java, Spring Boot, PostgreSQL, configuration or infrastructure.

- Identify affected existing features and shared dependencies before testing. Cover
  existing happy paths, validation, error handling, authorization and data integrity,
  not only the new or changed behavior.
- Run focused tests during development, then the full backend suite with
  `mvn clean verify` from the backend module before declaring the change complete.
  Rerun the affected checks and full suite if subsequent software changes invalidate
  their results. Do not report results from an earlier code/environment version as current.
- Add a regression test for a fixed bug when practical; it should reproduce the
  original failure and verify the corrected behavior without weakening existing tests.
- For API changes, verify existing contracts and relevant integration flows. For schema
  changes, verify Flyway/Hibernate and upgrade compatibility with existing data. For
  performance or environment changes, also verify startup and affected runtime flows;
  performance improvement alone does not prove behavioral compatibility.
- Use isolated test data and PostgreSQL-compatible tests; never alter real data for QA.
- Investigate and fix regressions before completion. Do not skip, disable or weaken
  tests to hide failures. If verification is blocked, report the reason, affected
  features and checks still needed; do not claim they passed or the change is verified.
- At handoff, report commands, tested code/environment, results and any unverified
  behavior. Guidance-only or documentation-only edits that cannot affect software
  behavior require content/diff checks, not an unnecessary application test rerun.

---

## 31. PostgreSQL Testing

Do not assume H2 behaves identically to PostgreSQL.

PostgreSQL-specific behavior should be tested against a compatible PostgreSQL environment when required.

Database tests should verify important constraints when relevant:

```text
UNIQUE
FOREIGN KEY
CHECK
```

---

## 32. Flyway

Never edit an already-applied migration.

Never solve entity validation problems by changing historical migrations.

Create a new migration for genuine schema changes.

Run migration validation after database changes.

---

## 33. Hibernate

Hibernate must use:

```text
ddl-auto=validate
```

Do not switch to `update` to make an entity work.

Schema mismatch means the mapping/schema must be investigated.

---

## 34. AI-Specific Rules

AI agents must not:

- expand issue scope
- implement future issues
- modify unrelated files
- silently change architecture
- silently change database design
- add dependencies without justification
- disable security controls
- weaken tests
- replace working implementations unnecessarily
- modify applied Flyway migrations

AI agents must inspect existing implementation before generating replacements.

---

## 35. Definition of Code Complete

Before declaring work complete:

- [ ] Code compiles
- [ ] Relevant tests pass
- [ ] Regression tests pass for previously working features on the final code/environment
- [ ] Acceptance criteria pass
- [ ] Flyway validation passes when relevant
- [ ] Hibernate validation passes when relevant
- [ ] No applied migrations were changed
- [ ] No unrelated files were modified
- [ ] No secrets were committed
- [ ] Important errors are handled
- [ ] Changed code follows project architecture

## 36. Test isolation from the developer environment

Automated tests must never read the developer `.env` (it may select a real payment provider with real credentials) and must never contact a real external service.
`pom.xml` sets `APP_DOTENV_IMPORT` for Surefire so `spring.config.import` skips `.env`, `AbstractCoreIntegrationTest` defaults `app.payment.provider=MOCK`, and `DotenvIsolationTest` guards this.
Run tests through Maven; a test started from an IDE without that property still gets the MOCK default from the base class. A suite that needs another provider sets it explicitly (TESTPAY, or PAYOS against the loopback stub).

## List and lookup endpoints — Issue #107

- A list that can grow is paginated in the database: `page` (from 0, default 0), `size` (default 20, max 100), `sort` = `field,asc|desc`
  from the endpoint's approved fields; anything else is 400 (`common.request.PageQuery`). Response: `{content, page, size, totalElements,
  totalPages}`. Always add a tie-break so pages are stable. Lists small by design (work order tasks, pairing codes) stay plain lists.
- A select box never loads a list: `GET .../options?q=` (`common.request.OptionQuery`) returns at most 20 rows, `q` a case-insensitive literal
  substring, inactive / expired rows only on request.
- A screen calls a fixed number of APIs: give it one aggregated read (like `GET /machines/{id}/stock-map`) instead of one call per row.
