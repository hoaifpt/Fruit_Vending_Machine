# Issue #151 — An Offline Machine Takes No Orders

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/151
Branch: feature/151-offline-machine-no-orders (from origin/dev 272eb59), in the backend folder. Backend only.

## Scope delivered
- machine/service/MachineSaleGate.check(machine, now) → Optional<SaleBlockReason> (machine/enums: OFFLINE, MAINTENANCE, INACTIVE):
  status first (MAINTENANCE, then INACTIVE), then ConnectivityEvaluator (ONLINE / WARNING sell; OFFLINE / NEVER_SEEN → OFFLINE).
- KioskCatalogService: acceptingOrders from the gate; KioskCatalogResponse.reason (null while selling).
- OrderService.createOrder: under the machine row lock, before the open-order limit and the reservation: OFFLINE → 409 MACHINE_OFFLINE
  params {machineCode}; MAINTENANCE / INACTIVE → 409 MACHINE_NOT_ACCEPTING_ORDERS params {reason} (new ErrorCode). Resume / payment of
  existing orders unchanged.
- Docs: catalog and order operation descriptions, KioskCatalogResponse, docs/machine-onboarding.md B6, README.
- Tests: MachineOfflineSalesIntegrationTest (ONLINE, Last Will, WARNING 90 s / OFFLINE 181 s, NEVER_SEEN, MAINTENANCE / INACTIVE, back
  online). AbstractOrderIntegrationTest simulates the firmware heartbeat at the test clock's time before each kiosk call (simulateHeartbeats;
  never revives a machine whose Last Will is newer than its last message).

## Database impact
None.

## Status and verification
See HANDOFF.md.
