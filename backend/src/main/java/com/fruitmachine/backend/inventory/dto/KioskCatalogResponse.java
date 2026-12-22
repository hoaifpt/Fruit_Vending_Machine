package com.fruitmachine.backend.inventory.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

@Schema(description = "Products of the kiosk's own machine that can be dispensed now: at least one slot has a sellable head bowl of the product. One order buys exactly one bowl. No slot, inventory item or batch identifiers are exposed.")
public record KioskCatalogResponse(UUID machineId, String machineCode,
        @Schema(description = "true when the machine is ACTIVE and connected (issue #151); products is empty otherwise.") boolean acceptingOrders,
        @Schema(nullable = true, description = "Issue #151: null when acceptingOrders is true; else OFFLINE, MAINTENANCE or INACTIVE. A machine back "
                + "online sells again on the next poll.") com.fruitmachine.backend.machine.enums.SaleBlockReason reason,
        List<KioskCatalogProductResponse> products) {
}
