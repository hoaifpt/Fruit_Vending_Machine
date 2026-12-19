# Issue #166 — [BE] Version Check on Products, Batches, Machines, Slots and Customer Reports

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/166
Branch: feature/166-edit-versions (from origin/dev c2c352e), in the backend folder. Backend only. Migration V55.

## Scope delivered
- V55: version on products, product_batches, customer_reports (JPA @Version); edit_version on machines, machine_slots.
- common/error/Versions.require(expected, current): present and different → 409 STALE_VERSION, params.currentVersion; null → no check. Called
  right after the row lock in ProductService (update, status, image upload / delete), ProductBatchService.unblockSale, MachineService (update,
  status, image upload / delete), MachineSlotService (update, status), CustomerReportAdminService (review, resolve, reject),
  ReportActionService (confirm-refund, check-batch; report version).
- Machine / MachineSlot.editVersion: column not insertable / updatable; repositories bumpEditVersion (native UPDATE) after an API edit, so system
  writes (presence SQL, JPA gate / head / firmware writes, even from a stale entity) never change it.
- Requests + optional version (JSON field; ?version= or form field for image upload / delete and review). Responses + version
  (ProductResponse, ProductBatchResponse, MachineResponse, MachineSlotResponse, CustomerReportDetail / SummaryResponse).
- config/EditVersionOpenApi: 409 STALE_VERSION documented on the 16 edit operations (registered before the error contract).
- Tests: common/EditVersionIntegrationTest (product, batch, machine with heartbeats and a stale system write, slot with gate / head writes),
  CustomerReportIntegrationTest version test; field lists and constructors adapted; migration counts to V55.

## Status and verification
See HANDOFF.md.
