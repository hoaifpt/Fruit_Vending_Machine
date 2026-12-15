# Issue #147 — [BE] Stable Error Codes in Every Error Response

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/147
Branch: feature/147-stable-error-codes (from origin/dev d534cb8), in the backend folder. Backend only.

## Scope delivered
- common/error: ErrorCode (every code with a one-line description), FieldErrorItem, ApiException (status, explicit code, params, field errors,
  headers), ErrorCodes (prefix → code, status defaults), ValidationCodes (Bean Validation → field code + params), ErrorResponses (builder;
  app.errors.strict-codes=true in surefire turns an undocumented prefix into a 500).
- ApiErrorResponse: + code (never null), params; fieldErrors is a list. All exceptions extend ApiException; ConflictException details → params.
- GlobalExceptionHandler: one ApiException handler; validation (REQUIRED, TOO_LONG, MIN, …), UNKNOWN_FIELD (any-setter and unrecognized
  property), MALFORMED_BODY, INVALID_ID / INVALID_VALUE (+ allowed), REQUIRED for missing params / parts, CONCURRENT_UPDATE (optimistic
  lock), DUPLICATE with field for unique violations (known constraint names only), INVALID_CREDENTIALS. SecurityErrorHandler and the webhook
  controller use the status defaults.
- Explicit codes / params (§4): batches, loading (SLOT_CAPACITY_EXCEEDED, BATCH_QUANTITY_EXCEEDED), machine thresholds, kiosk credential
  prefix, images, accounts (SELF_STATUS_CHANGE, LAST_ADMIN, PASSWORD_POLICY, CURRENT_PASSWORD_WRONG, PASSWORD_MISMATCH, PASSWORD_UNCHANGED),
  ASSIGNEE_INVALID, ALERT_RESOLVED, CONCURRENT_UPDATE, EXCEEDS_FREE_SPACE, LINE_EXCEEDS_FREE_SPACE, JAM_LOWER_GATE_ONLY, COLUMN_OPEN,
  REMOVED_COUNT_EXCEEDS_STOCK, DUPLICATE (sku, batchCode, email, code, slotCode).
- OpenAPI: ErrorCode schema (description + x-enum-descriptions), FieldErrorItem, every error example gets code and list fieldErrors
  (ErrorContractOpenApi, registered last in OpenApiConfig).
- Tests: GlobalExceptionHandlerTest (every handler), ErrorCodeContractTest (source scan, api.yaml ErrorCode, every JSON error response is
  ApiErrorResponse, examples carry codes), ErrorBodies helper; tests reading fieldErrors moved to the list form.

## Database impact
None.

## Status and verification
See HANDOFF.md.
