package com.fruitmachine.backend.customerreport.entity;

import com.fruitmachine.backend.common.entity.BaseEntity;
import com.fruitmachine.backend.customerreport.enums.ReportResolution;
import com.fruitmachine.backend.customerreport.enums.ReportStatus;
import com.fruitmachine.backend.customerreport.enums.ReportType;
import com.fruitmachine.backend.customerreport.enums.ReportVerdict;
import com.fruitmachine.backend.machine.entity.Machine;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.workorder.entity.WorkOrder;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A customer incident report (issue #74). Contact data (name, phone, email) is personal data: never copied into work orders,
 * notifications or logs, masked in lists and shown in full only to CUSTOMER_REPORT_MANAGE holders.
 */
@Entity
@Table(name = "customer_reports")
@Getter
@Setter
@NoArgsConstructor
public class CustomerReport extends BaseEntity {
    @Column(name = "code", length = 32, nullable = false, unique = true)
    private String code;

    @Column(name = "machine_id", nullable = false)
    private UUID machineId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "machine_id", insertable = false, updatable = false)
    @Setter(AccessLevel.NONE)
    private Machine machine;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "type", length = 24, nullable = false)
    private ReportType type;

    @Column(name = "description", length = 1000)
    private String description;

    @Column(name = "order_code_input", length = 64)
    private String orderCodeInput;

    @Column(name = "order_id")
    private UUID orderId;

    /** Issue #113: the open report of the same order this submission was added to; it shares that report's status, decision and work order. */
    @Column(name = "parent_report_id", updatable = false)
    private UUID parentReportId;

    @Column(name = "batch_id")
    private UUID batchId;

    /** Issue #114: the column the sold bowl came from (with batchId). */
    @Column(name = "slot_id")
    private UUID slotId;

    /** Issue #114: null for reports from before the two forms. */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "form", length = 8, updatable = false)
    private com.fruitmachine.backend.customerreport.enums.ReportForm form;

    /** Issue #114: bank details (ReportBankCipher), written once, deleted by ReportBankPurgeJob. */
    @Column(name = "bank_name", length = 100, updatable = false)
    private String bankName;

    @Column(name = "bank_account_number_enc", updatable = false)
    private String bankAccountNumberEnc;

    @Column(name = "bank_account_last4", length = 4, updatable = false)
    private String bankAccountLast4;

    @Column(name = "bank_account_holder_enc", length = 512, updatable = false)
    private String bankAccountHolderEnc;

    @Column(name = "bank_purged_at", columnDefinition = "timestamptz", insertable = false, updatable = false)
    private Instant bankPurgedAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "verdict", length = 32, nullable = false)
    private ReportVerdict verdict;

    @Column(name = "contact_name", length = 100)
    private String contactName;

    @Column(name = "contact_phone", length = 20)
    private String contactPhone;

    @Column(name = "contact_email", length = 254)
    private String contactEmail;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", length = 16, nullable = false)
    private ReportStatus status = ReportStatus.NEW;

    @Column(name = "work_order_id")
    private UUID workOrderId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "work_order_id", insertable = false, updatable = false)
    @Setter(AccessLevel.NONE)
    private WorkOrder workOrder;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "resolution", length = 24)
    private ReportResolution resolution;

    @Column(name = "resolution_note", length = 1000)
    private String resolutionNote;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "resolved_by")
    private User resolvedBy;

    @Column(name = "resolved_at", columnDefinition = "timestamptz")
    private Instant resolvedAt;

    /** HMAC-SHA256 (hex) of the client IP under a server secret; the raw IP is never stored. */
    @Column(name = "source_ip_hash", length = 64, nullable = false)
    private String sourceIpHash;

    /** Issue #166: optimistic version the forms send back (stale -> 409 STALE_VERSION); every change bumps it. */
    @jakarta.persistence.Version
    @jakarta.persistence.Column(name = "version", nullable = false)
    @lombok.Setter(lombok.AccessLevel.NONE)
    private Long version;
}
