package com.fruitmachine.backend.persistence;

import com.fruitmachine.backend.alert.entity.Alert;
import com.fruitmachine.backend.alert.enums.AlertSeverity;
import com.fruitmachine.backend.alert.enums.AlertType;
import com.fruitmachine.backend.audit.entity.AuditLog;
import com.fruitmachine.backend.dispense.entity.DispenseCommand;
import com.fruitmachine.backend.dispense.enums.DispenseStatus;
import com.fruitmachine.backend.inventory.entity.InventoryItem;
import com.fruitmachine.backend.inventory.entity.InventoryTransaction;
import com.fruitmachine.backend.inventory.enums.InventoryTransactionType;
import com.fruitmachine.backend.machine.entity.Machine;
import com.fruitmachine.backend.machine.entity.MachineEvent;
import com.fruitmachine.backend.machine.entity.MachineSlot;
import com.fruitmachine.backend.order.entity.Order;
import com.fruitmachine.backend.order.entity.OrderItem;
import com.fruitmachine.backend.order.entity.OrderItemAllocation;
import com.fruitmachine.backend.payment.entity.Payment;
import com.fruitmachine.backend.payment.entity.PaymentWebhookLog;
import com.fruitmachine.backend.product.entity.Product;
import com.fruitmachine.backend.product.entity.ProductBatch;
import com.fruitmachine.backend.user.entity.Role;
import com.fruitmachine.backend.sensor.entity.SensorReading;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.user.entity.UserRole;
import com.fruitmachine.backend.user.entity.UserRoleId;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.flywaydb.core.Flyway;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.persister.entity.AbstractEntityPersister;
import org.hibernate.tool.schema.spi.SchemaManagementException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "spring.config.import=", webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers
class EntityMappingTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = com.fruitmachine.backend.support.TestPostgres.create();

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        byte[] key = new byte[32];
        new java.security.SecureRandom().nextBytes(key);
        registry.add("security.jwt.secret", () -> java.util.Base64.getEncoder().encodeToString(key));
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("app.bootstrap.admin.email", () -> "bootstrap-mapping@example.invalid");
        registry.add("app.bootstrap.admin.password", () -> "Test-only-bootstrap-passphrase!");
    }

    @Autowired EntityManager entityManager;
    @Autowired EntityManagerFactory entityManagerFactory;
    @Autowired JdbcTemplate jdbc;
    @Autowired Environment environment;
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper objectMapper;
    @Autowired Flyway flyway;

    @Test
    void healthChecksRealDatabaseWithoutExposingConfiguration() throws Exception {
        assertThat(jdbc.queryForObject("SELECT 1", Integer.class)).isEqualTo(1);
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        var health = http.getForEntity("/actuator/health", String.class);
        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(objectMapper.readTree(health.getBody()))
                .isEqualTo(JsonNodeFactory.instance.objectNode().put("status", "UP"));
        // Security now rejects unauthenticated access before MVC endpoint lookup.
        assertThat(http.getForEntity("/actuator/env", String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(http.getForEntity("/actuator/configprops", String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    /** Issue #197 (IMG-1): over real HTTP, where the container's own limits apply. */
    @Test
    void aPhotoOverTenMegabytesGetsTheLimitNotABare413() throws Exception {
        String token = jdbc.queryForObject("INSERT INTO machines (code, name, status) VALUES ('IMG-197', 'IMG-197', 'ACTIVE') RETURNING report_token", String.class);
        var parts = new org.springframework.util.LinkedMultiValueMap<String, Object>();
        var headers = new org.springframework.http.HttpHeaders();
        headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
        parts.add("report", new org.springframework.http.HttpEntity<>("{\"type\":\"MACHINE_FAULT\",\"description\":\"x\",\"consent\":true}", headers));
        parts.add("photos", new org.springframework.core.io.ByteArrayResource(new byte[10 * 1024 * 1024 + 1]) {
            @Override
            public String getFilename() {
                return "big.jpg";
            }
        });
        var response = http.postForEntity("/api/v1/public/report-forms/" + token + "/reports", parts, String.class);
        assertThat(response.getStatusCode()).as(response.getBody()).isEqualTo(HttpStatus.BAD_REQUEST);
        var field = com.fruitmachine.backend.support.ErrorBodies.field(objectMapper.readTree(response.getBody()), "photos");
        assertThat(field.path("code").asText()).isEqualTo("IMAGE_TOO_LARGE");
        assertThat(field.path("params").path("maxBytes").asInt()).isEqualTo(10_485_760);
    }

    @Test
    void validatesFlywaySchemaAndMapsEveryBusinessTableAndColumn() {
        assertThat(environment.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
        assertThat(environment.getProperty("spring.jpa.generate-ddl")).isEqualTo("false");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE success", Integer.class))
                .isEqualTo(58);

        var entities = entityManagerFactory.getMetamodel().getEntities();
        assertThat(entities).hasSize(43);
        Set<String> tables = jdbc.queryForList("""
                SELECT table_name FROM information_schema.tables
                WHERE table_schema = 'public' AND table_type = 'BASE TABLE'
                AND table_name <> 'flyway_schema_history'
                """, String.class).stream().collect(Collectors.toSet());
        assertThat(entities.stream().map(e -> e.getJavaType().getAnnotation(Table.class).name())
                .collect(Collectors.toSet())).isEqualTo(tables);

        var sessionFactory = entityManagerFactory.unwrap(SessionFactoryImplementor.class);
        Map<String, String> tableFeatures = Map.ofEntries(
                Map.entry("users", "user"), Map.entry("roles", "user"), Map.entry("user_roles", "user"),
                Map.entry("permissions", "user"), Map.entry("role_permissions", "user"),
                Map.entry("machines", "machine"), Map.entry("machine_slots", "machine"),
                Map.entry("machine_events", "machine"), Map.entry("products", "product"),
                Map.entry("product_batches", "product"), Map.entry("inventory_items", "inventory"),
                Map.entry("inventory_transactions", "inventory"), Map.entry("sensor_readings", "sensor"),
                Map.entry("alerts", "alert"), Map.entry("orders", "order"), Map.entry("order_items", "order"),
                Map.entry("order_item_allocations", "order"), Map.entry("payments", "payment"),
                Map.entry("payment_webhook_logs", "payment"), Map.entry("dispense_commands", "dispense"),
                Map.entry("audit_logs", "audit"), Map.entry("kiosk_credentials", "machine.kiosk"),
                Map.entry("notifications", "notification"), Map.entry("pricing_settings", "pricing"), Map.entry("inventory_settings", "inventory"),
                Map.entry("maintenance_commands", "maintenance"), Map.entry("maintenance_command_loads", "maintenance"), Map.entry("work_orders", "workorder"),
                Map.entry("work_order_alerts", "workorder"), Map.entry("work_order_events", "workorder"),
                Map.entry("restock_lines", "restock"), Map.entry("maintenance_plans", "maintenanceplan"),
                Map.entry("customer_reports", "customerreport"), Map.entry("customer_report_photos", "customerreport"),
                Map.entry("kiosk_pairing_codes", "machine.kiosk"),
                Map.entry("media_files", "media"), Map.entry("work_order_checklist_items", "workorder.evidence"),
                Map.entry("work_order_attachments", "workorder.evidence"), Map.entry("maintenance_plan_checklist_items", "maintenanceplan"),
                Map.entry("work_order_tasks", "workorder.task"), Map.entry("maintenance_plan_task_templates", "maintenanceplan"),
                Map.entry("refresh_tokens", "auth"), Map.entry("password_reset_tokens", "auth"));
        for (var entity : entities) {
            String table = entity.getJavaType().getAnnotation(Table.class).name();
            assertThat(entity.getJavaType().getPackageName()).as("Feature owner of %s", table)
                    .isEqualTo("com.fruitmachine.backend." + tableFeatures.get(table) + ".entity");
            var persister = (AbstractEntityPersister) sessionFactory.getMappingMetamodel()
                    .getEntityDescriptor(entity.getJavaType());
            Set<String> mappedColumns = new HashSet<>(Arrays.asList(persister.getIdentifierColumnNames()));
            for (String property : persister.getPropertyNames()) {
                mappedColumns.addAll(Arrays.asList(persister.getPropertyColumnNames(property)));
            }
            Set<String> databaseColumns = new HashSet<>(jdbc.queryForList("""
                    SELECT column_name FROM information_schema.columns
                    WHERE table_schema = 'public' AND table_name = ?
                    """, String.class, table));
            assertThat(mappedColumns).as("All columns of %s", table).isEqualTo(databaseColumns);
        }
    }

    @Test
    @Transactional
    void persistsAndReloadsAllEntitiesIncludingCompositeKeysJsonAndHistory() {
        User user = new User();
        user.setEmail("entity-test@example.com");
        // Opaque fixture hash; this test does not implement password authentication.
        user.setPasswordHash("$2a$10$fixtureHashOnlyNotAnActualLoginCredential");
        user.setFullName("Entity mapping test");
        entityManager.persist(user);
        Role admin = entityManager.createQuery("select r from Role r where r.name = :name", Role.class)
                .setParameter("name", "ADMIN").getSingleResult();
        UserRole membership = new UserRole();
        membership.setUser(user);
        membership.setRole(admin);
        entityManager.persist(membership);

        Machine machine = new Machine();
        machine.setCode("ENTITY-TEST");
        machine.setName("Entity test machine");
        entityManager.persist(machine);
        MachineSlot slot = new MachineSlot();
        slot.setMachine(machine);
        slot.setSlotCode("A");
        slot.setCapacity(10);
        entityManager.persist(slot);

        Product product = new Product();
        product.setSku("ENTITY-TEST");
        product.setName("Fruit bowl");
        product.setDescription("PostgreSQL text mapping");
        product.setPrice(new BigDecimal("35000.00"));
        entityManager.persist(product);
        ProductBatch batch = new ProductBatch();
        batch.setBatchCode("ENTITY-TEST");
        batch.setProduct(product);
        batch.setQuantity(2);
        batch.setManufacturedAt(Instant.now().minus(1, ChronoUnit.HOURS));
        batch.setExpiresAt(Instant.now().plus(1, ChronoUnit.DAYS));
        batch.setCreatedBy(user);
        entityManager.persist(batch);
        InventoryItem bowl = new InventoryItem();
        bowl.setBatch(batch);
        bowl.setSlot(slot);
        bowl.setLoadedAt(Instant.now());
        entityManager.persist(bowl);
        InventoryItem warehouseBowl = new InventoryItem();
        warehouseBowl.setBatch(batch);
        entityManager.persist(warehouseBowl);

        SensorReading reading = new SensorReading();
        reading.setMachine(machine);
        reading.setTemperature(new BigDecimal("4.25"));
        reading.setRecordedAt(Instant.now().minus(10, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MICROS));
        entityManager.persist(reading);
        Alert alert = new Alert();
        alert.setMachine(machine);
        alert.setType(AlertType.LOW_STOCK);
        alert.setSeverity(AlertSeverity.WARNING);
        alert.setTitle("Low stock");
        alert.setDedupeKey("ENTITY_TEST:" + java.util.UUID.randomUUID());
        entityManager.persist(alert);

        Order order = new Order();
        order.setOrderCode("ENTITY-TEST");
        order.setMachine(machine);
        order.setSubtotal(new BigDecimal("70000.00"));
        order.setTotalAmount(new BigDecimal("70000.00"));
        Instant orderExpiry = Instant.now().plusSeconds(300).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        order.setExpiresAt(orderExpiry);
        entityManager.persist(order);
        com.fruitmachine.backend.machine.kiosk.entity.KioskCredential credential = new com.fruitmachine.backend.machine.kiosk.entity.KioskCredential();
        credential.setMachine(machine);
        credential.setKeyPrefix("entitytest01");
        credential.setSecretHash("c".repeat(64));
        credential.setCreatedBy(user);
        entityManager.persist(credential);
        entityManager.flush();
        UUID credentialId = credential.getId();
        OrderItem line = new OrderItem();
        line.setOrder(order);
        line.setProduct(product);
        line.setQuantity(2);
        line.setOriginalUnitPrice(new BigDecimal("35000.00"));
        line.setUnitPrice(new BigDecimal("35000.00"));
        line.setTotalPrice(new BigDecimal("70000.00"));
        entityManager.persist(line);
        OrderItemAllocation allocation = new OrderItemAllocation();
        allocation.setOrderItem(line);
        allocation.setInventoryItem(bowl);
        entityManager.persist(allocation);
        for (int attempt = 0; attempt < 2; attempt++) {
            Payment payment = new Payment();
            payment.setOrder(order);
            payment.setProvider("PAYOS");
            payment.setAmount(new BigDecimal("70000.00"));
            payment.setQrCode("https://example.invalid/qr");
            entityManager.persist(payment);
        }
        PaymentWebhookLog webhook = new PaymentWebhookLog();
        webhook.setProvider("PAYOS");
        webhook.setOrderCode("UNRECOGNIZED-ORDER");
        webhook.setRawBody("{\"amount\":70000}");
        webhook.setRawPayload(JsonNodeFactory.instance.objectNode().put("amount", 70000));
        webhook.setSignature("fixture-signature");
        entityManager.persist(webhook);

        // Flush referenced rows before composite-key associations are loaded.
        entityManager.flush();
        DispenseCommand command = new DispenseCommand();
        command.setCommandCode("ENTITY-TEST");
        command.setOrderId(order.getId());
        command.setMachineId(machine.getId());
        command.setSlotId(slot.getId());
        command.setInventoryItemId(bowl.getId());
        entityManager.persist(command);
        InventoryTransaction history = new InventoryTransaction();
        history.setInventoryItem(bowl);
        history.setMachineId(machine.getId());
        history.setSlotId(slot.getId());
        history.setType(InventoryTransactionType.LOAD);
        history.setPerformedBy(user);
        entityManager.persist(history);
        InventoryTransaction warehouseHistory = new InventoryTransaction();
        warehouseHistory.setInventoryItem(warehouseBowl);
        warehouseHistory.setType(InventoryTransactionType.ADJUSTMENT);
        entityManager.persist(warehouseHistory);
        MachineEvent event = new MachineEvent();
        event.setMachine(machine);
        event.setEventType("BOOT");
        event.setPayload(JsonNodeFactory.instance.objectNode().put("firmware", "test"));
        // V16: a MACHINE row carries the envelope messageId.
        event.setMessageId("entity-test-1");
        entityManager.persist(event);
        AuditLog audit = new AuditLog();
        audit.setUser(user);
        audit.setAction("ENTITY_TEST");
        audit.setEntityType("machine");
        audit.setEntityId(machine.getId());
        audit.setNewValue(JsonNodeFactory.instance.objectNode().put("status", "ACTIVE"));
        entityManager.persist(audit);
        entityManager.flush();

        assertThat(user.getCreatedAt()).isNotNull();
        assertThat(user.getUpdatedAt()).isNotNull();
        assertThat(webhook.getReceivedAt()).isNotNull();
        assertThat(reading.getId()).isPositive();
        UUID commandId = command.getId();
        UUID historyId = history.getId();
        UserRoleId membershipId = membership.getId();
        Instant recordedAt = reading.getRecordedAt();
        entityManager.clear();

        DispenseCommand loaded = entityManager.find(DispenseCommand.class, commandId);
        assertThat(loaded.getOrder().getMachine().getId()).isEqualTo(machine.getId());
        assertThat(loaded.getSlot().getId()).isEqualTo(slot.getId());
        assertThat(loaded.getMachine().getId()).isEqualTo(machine.getId());
        assertThat(loaded.getInventoryItem().getBatch().getProduct().getId()).isEqualTo(product.getId());
        assertThat(loaded.getStatus()).isEqualTo(DispenseStatus.PENDING);
        assertThat(entityManager.find(UserRole.class, membershipId).getRole().getName()).isEqualTo("ADMIN");
        // Issue #48: Role.permissions through the RolePermission join entity (seeded by V13, read only here).
        Role reloadedAdmin = entityManager.find(Role.class, membership.getRole().getId());
        assertThat(reloadedAdmin.getPermissions()).extracting(com.fruitmachine.backend.user.entity.Permission::getCode)
                .containsExactlyInAnyOrderElementsOf(com.fruitmachine.backend.security.permission.Permissions.ALL);
        var grant = reloadedAdmin.getPermissionGrants().iterator().next();
        assertThat(grant.getId().getRoleId()).isEqualTo(reloadedAdmin.getId());
        assertThat(grant.getId().getPermissionId()).isEqualTo(grant.getPermission().getId());
        assertThat(entityManager.find(com.fruitmachine.backend.user.entity.Permission.class, grant.getPermission().getId()).getCreatedAt()).isNotNull();
        assertThat(entityManager.find(User.class, user.getId()).getRoleMemberships()).hasSize(1);
        var reloadedCredential = entityManager.find(com.fruitmachine.backend.machine.kiosk.entity.KioskCredential.class, credentialId);
        assertThat(reloadedCredential.getMachine().getId()).isEqualTo(machine.getId());
        assertThat(reloadedCredential.getMachineId()).isEqualTo(machine.getId());
        assertThat(reloadedCredential.getStatus()).isEqualTo(com.fruitmachine.backend.machine.kiosk.enums.KioskCredentialStatus.ACTIVE);
        assertThat(reloadedCredential.getCreatedAt()).isNotNull();
        assertThat(reloadedCredential.getCreatedBy().getId()).isEqualTo(user.getId());
        assertThat(reloadedCredential.getRevokedAt()).isNull();
        assertThat(entityManager.find(Order.class, order.getId()).getExpiresAt()).isEqualTo(orderExpiry);
        assertThat(entityManager.find(Order.class, order.getId()).getItems()).hasSize(1);
        assertThat(entityManager.find(Order.class, order.getId()).getPayments()).hasSize(2);
        assertThat(entityManager.find(OrderItem.class, line.getId()).getAllocations()).hasSize(1);
        assertThat(entityManager.find(PaymentWebhookLog.class, webhook.getId()).getRawPayload().get("amount").asInt()).isEqualTo(70000);
        assertThat(entityManager.find(MachineEvent.class, event.getId()).getPayload().get("firmware").asText()).isEqualTo("test");
        assertThat(entityManager.find(AuditLog.class, audit.getId()).getNewValue().get("status").asText()).isEqualTo("ACTIVE");
        assertThat(entityManager.find(SensorReading.class, reading.getId()).getRecordedAt()).isEqualTo(recordedAt);
        assertThat(entityManager.find(InventoryItem.class, warehouseBowl.getId()).getSlot()).isNull();
        assertThat(entityManager.find(InventoryTransaction.class, warehouseHistory.getId()).getSlot()).isNull();
        InventoryTransaction loadedHistory = entityManager.find(InventoryTransaction.class, historyId);
        assertThat(loadedHistory.getSlot().getMachine().getId()).isEqualTo(machine.getId());
        // @Immutable must not emit UPDATE; the database trigger is a second line of protection.
        loadedHistory.setType(InventoryTransactionType.ADJUSTMENT);
        entityManager.flush();
        assertThat(jdbc.queryForObject("SELECT type FROM inventory_transactions WHERE id = ?", String.class, historyId))
                .isEqualTo("LOAD");
        Product loadedProduct = entityManager.find(Product.class, product.getId());
        Instant beforeUpdate = loadedProduct.getUpdatedAt();
        Instant originalCreatedAt = loadedProduct.getCreatedAt();
        loadedProduct.setPrice(new BigDecimal("40000.00"));
        entityManager.flush();
        assertThat(loadedProduct.getUpdatedAt()).isAfter(beforeUpdate);
        Instant auditedUpdate = loadedProduct.getUpdatedAt();
        entityManager.refresh(loadedProduct);
        assertThat(loadedProduct.getCreatedAt()).isEqualTo(originalCreatedAt);
        assertThat(loadedProduct.getUpdatedAt()).isEqualTo(auditedUpdate);
        assertThat(entityManager.find(OrderItem.class, line.getId()).getUnitPrice()).isEqualByComparingTo("35000.00");
    }

    @Test
    void validationRejectsMissingColumnAndDoesNotRepairSchema() {
        String schema = "mapping_validation_probe";
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .schemas(schema).defaultSchema(schema).locations("classpath:db/migration").load().migrate();
        jdbc.execute("ALTER TABLE mapping_validation_probe.products DROP COLUMN image_url");
        Configuration config = new Configuration();
        entityManagerFactory.getMetamodel().getEntities().forEach(e -> config.addAnnotatedClass(e.getJavaType()));
        config.setProperty("hibernate.connection.url", POSTGRES.getJdbcUrl());
        config.setProperty("hibernate.connection.username", POSTGRES.getUsername());
        config.setProperty("hibernate.connection.password", POSTGRES.getPassword());
        config.setProperty("hibernate.hbm2ddl.auto", "validate");
        config.setProperty("hibernate.default_schema", schema);
        assertThatThrownBy(() -> {
            try (SessionFactory ignored = config.buildSessionFactory()) {
                throw new AssertionError("Schema validation unexpectedly passed");
            }
        }).isInstanceOf(SchemaManagementException.class).hasMessageContaining("image_url");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM information_schema.columns
                WHERE table_schema = ? AND table_name = 'products' AND column_name = 'image_url'
                """, Integer.class, schema)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'products' AND column_name = 'image_url'
                """, Integer.class)).isEqualTo(1);
    }
}
