package com.fruitmachine.backend.audit.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** Issue #137: documentation of {@code AuditEntityType} in api.yaml; the values are AuditActions.ENTITY_TYPES. AuditActionCodesTest keeps both in step. */
@Schema(name = "AuditEntityType", enumAsRef = true, description = "Issue #137: the kind of record an audit entry is about (entityType).")
public enum AuditEntityType {
    Product,
    ProductBatch,
    Machine,
    WorkOrder,
    WorkOrderTask,
    RestockLine,
    Alert,
    MaintenanceCommand,
    MAINTENANCE_PLAN,
    DispenseCommand,
    Payment,
    CustomerReport,
    SalesReport,
    INVENTORY_SETTINGS,
    PRICING_SETTINGS,
    User,
    Role
}
