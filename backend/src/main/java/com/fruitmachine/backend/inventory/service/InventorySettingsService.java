package com.fruitmachine.backend.inventory.service;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fruitmachine.backend.common.exception.ConflictException;
import com.fruitmachine.backend.inventory.dto.InventorySettingsResponse;
import com.fruitmachine.backend.inventory.dto.UpdateInventorySettingsRequest;
import com.fruitmachine.backend.inventory.entity.InventorySettings;
import com.fruitmachine.backend.inventory.repository.InventorySettingsRepository;
import com.fruitmachine.backend.media.service.MediaAudit;
import com.fruitmachine.backend.pricing.dto.PricingActorResponse;
import com.fruitmachine.backend.realtime.event.DataChangedEvent;
import com.fruitmachine.backend.realtime.event.RealtimeTopic;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.user.repository.UserRepository;
import jakarta.validation.Valid;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/** Issue #110: the system default of the low-stock threshold. Read on every use (no cache); every real change writes one audit_logs row. */
@Service
@Validated
@RequiredArgsConstructor
public class InventorySettingsService {
    public static final String AUDIT_ACTION = "INVENTORY_SETTINGS_UPDATED";
    public static final String AUDIT_ENTITY = "INVENTORY_SETTINGS";

    private final InventorySettingsRepository settings;
    private final UserRepository users;
    private final MediaAudit audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.HAS_INVENTORY_READ)
    public InventorySettingsResponse get() {
        return response(required(settings.findCurrent()));
    }

    /** Whole replacement under the row lock; another version than the stored one is 409; the same value changes nothing (no audit row). */
    @Transactional
    @PreAuthorize(Permissions.HAS_MACHINE_WRITE)
    public InventorySettingsResponse update(@Valid UpdateInventorySettingsRequest request) {
        InventorySettings row = required(settings.findCurrentForUpdate());
        if (!row.getVersion().equals(request.version()))
            throw new ConflictException(com.fruitmachine.backend.common.error.ErrorCode.CONCURRENT_UPDATE, java.util.Map.of(), "The inventory settings were changed by someone else; reload them and try again");
        int before = row.getDefaultLowStockThreshold(), after = request.defaultLowStockThreshold();
        if (before == after) return response(row);
        row.setDefaultLowStockThreshold(after);
        row.setUpdatedAt(clock.instant().truncatedTo(ChronoUnit.MICROS));
        row.setUpdatedBy(users.getReferenceById(MediaAudit.actorId()));
        settings.flush();
        audit.write(AUDIT_ACTION, AUDIT_ENTITY, row.getId(), JsonNodeFactory.instance.objectNode().put("defaultLowStockThreshold", before),
                JsonNodeFactory.instance.objectNode().put("defaultLowStockThreshold", after));
        // Issue #208: every stock screen shows labels that follow the default.
        events.publishEvent(DataChangedEvent.of(RealtimeTopic.INVENTORY, null, null));
        return response(row);
    }

    private static InventorySettings required(Optional<InventorySettings> row) {
        return row.orElseThrow(() -> new IllegalStateException("inventory_settings row is missing (V37 seeds it)"));
    }

    private static InventorySettingsResponse response(InventorySettings row) {
        var by = row.getUpdatedBy();
        return new InventorySettingsResponse(row.getDefaultLowStockThreshold(), row.getVersion(), row.getUpdatedAt(),
                by == null ? null : new PricingActorResponse(by.getId(), by.getFullName()));
    }
}
