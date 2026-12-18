# Issue #162 — [BE] One Notification per Event in Clear Vietnamese, Correct Low-stock Alerts, Names and Labels

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/162
Branch: feature/162-notifications-labels (from origin/dev 58000d3), in the backend folder. Backend only. No migration.

## Scope delivered
- TB-1 one event: AlertEventListener opens / joins the work order first, then NotificationService.notifyAlert(alertId, workOrderId) (one
  ALERT naming it). WorkOrderService.createBySystem(..., announce=false) for alert and customer report work orders (no SYSTEM_CREATED).
  PublicReportService.announce: one CUSTOMER_REPORT with where, order, amount ("có thể hoàn"), work order. RefundCandidateNotifier skips orders
  with a customer report. A machine-reported dispense failure still gets its REFUND_CANDIDATE (money event).
- TB-1 texts: notification/text/NotificationTexts (type labels, fault and dispense reason labels, verdicts, money, time, where, work order
  sentence). WorkOrderNotifier titles "{what} phiếu {type} {WO}", DONE "{type} hoàn tất: {title}". AlertTemplates: HARDWARE_FAULT titles from
  the fault, dispense reasons in words, "hộp". "tô" → "hộp" in every runtime text.
- TB-1 fields: NotificationResponse + workOrderCode, workOrderType, workOrderTitle, workOrderStatus, assigneeName (WorkOrderRepository
  .findDetailsByIdIn, one query per page).
- RUN-9: HealthCheckQueries.slots uses STOCK_LEFT (AVAILABLE + RESERVED, ACTIVE product, not expiring within the hold, not sale-blocked); the
  dashboard keeps the head rule. LOW_STOCK notification text from the alert details.
- RUN-3: report work order descriptions and notes Vietnamese (verdict in words), batch recall description.
- BE-5: AlertResponse + acknowledgedByName, resolvedByName. BE-9: AuditLogResponse + targetLabel (one statement per entity type per page).
- Tests: NotificationTargetsIntegrationTest (one notification per event, text scan, low stock, names, labels) and adapted texts elsewhere.

## Status and verification
See HANDOFF.md.
