package com.fruitmachine.backend.workorder.evidence.entity;

import com.fruitmachine.backend.common.entity.UuidEntity;
import com.fruitmachine.backend.user.entity.User;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Issue #82 (V28): one checklist item of a work order, ticked by the executor while IN_PROGRESS. */
@Entity
@Table(name = "work_order_checklist_items")
@Getter
@Setter
@NoArgsConstructor
public class WorkOrderChecklistItem extends UuidEntity {
    @Column(name = "work_order_id", nullable = false, updatable = false)
    private UUID workOrderId;

    @Column(name = "position", nullable = false)
    private int position;

    @Column(name = "label", length = 200, nullable = false)
    private String label;

    @Column(name = "required", nullable = false)
    private boolean required = true;

    @Column(name = "photo_required", nullable = false)
    private boolean photoRequired;

    @Column(name = "checked_at", columnDefinition = "timestamptz")
    private Instant checkedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "checked_by")
    private User checkedBy;

    @Column(name = "note", length = 500)
    private String note;

    public boolean isChecked() {
        return checkedAt != null;
    }
}
