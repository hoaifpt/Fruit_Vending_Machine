package com.fruitmachine.backend.workorder.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * Issue #124: the multipart parts of a check-out except the photos, as the controller read them.
 *
 * @param resolveLinkedAlerts null = true
 */
public record CheckOutRequest(@NotBlank @Size(max = 2000) String note, @Valid List<LineVariance> lineVariances, Boolean resolveLinkedAlerts, Long version) {
    public CheckOutRequest {
        note = note == null ? null : note.strip();
    }

    public boolean resolvesLinkedAlerts() {
        return !Boolean.FALSE.equals(resolveLinkedAlerts);
    }
}
