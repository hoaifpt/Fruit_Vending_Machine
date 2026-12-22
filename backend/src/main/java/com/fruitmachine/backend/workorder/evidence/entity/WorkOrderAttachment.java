package com.fruitmachine.backend.workorder.evidence.entity;

import com.fruitmachine.backend.common.entity.UuidEntity;
import com.fruitmachine.backend.media.entity.MediaFile;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.workorder.evidence.enums.AttachmentPhase;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Issue #82 (V28): a photo attached to a work order. Soft delete only; the row and its media stay for the audit trail. */
@Entity
@Table(name = "work_order_attachments")
@Getter
@Setter
@NoArgsConstructor
public class WorkOrderAttachment extends UuidEntity {
    @Column(name = "work_order_id", nullable = false, updatable = false)
    private UUID workOrderId;

    @Column(name = "media_id", nullable = false, updatable = false)
    private UUID mediaId;

    @ManyToOne(fetch = FetchType.LAZY)
    @Setter(AccessLevel.NONE)
    @JoinColumn(name = "media_id", insertable = false, updatable = false)
    private MediaFile media;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "phase", length = 16, nullable = false, updatable = false)
    private AttachmentPhase phase;

    @Column(name = "checklist_item_id", updatable = false)
    private UUID checklistItemId;

    @Column(name = "caption", length = 300)
    private String caption;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "uploaded_by", nullable = false, updatable = false)
    private User uploadedBy;

    /** Set by the application clock (the on-site rule compares it with work_orders.started_at). */
    @Column(name = "uploaded_at", nullable = false, updatable = false, columnDefinition = "timestamptz")
    private Instant uploadedAt;

    @Column(name = "duplicate_of_attachment_id", updatable = false)
    private UUID duplicateOfAttachmentId;

    @Column(name = "deleted_at", columnDefinition = "timestamptz")
    private Instant deletedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "deleted_by")
    private User deletedBy;

    public boolean isDeleted() {
        return deletedAt != null;
    }
}
