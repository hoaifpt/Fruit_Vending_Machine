# Report 5 – Đếm test theo F-xx (BM04 Commitment)

Nguồn: test backend trên nhánh `feature/93-work-order-tasks` (`c93d4a9`, gồm toàn bộ `dev` tới #93), lần chạy `mvn clean verify`
ngày 08/12/2026 (943 lần chạy JUnit / 692 test method, 0 lỗi). Danh sách đầy đủ từng method, đã gán F-xx và level, ở
[backend-tests-by-feature.csv](backend-tests-by-feature.csv). Gán F-xx theo class (và theo tên method với `AlertIntegrationTest` và
plan trong work order), nên cần người phụ trách từng F rà lại.

Level theo trang Testing:

- **Component**: test không khởi động Spring, không dùng DB.
- **Integration**: Spring Boot test với PostgreSQL/Mosquitto (Testcontainers).

Test giao diện (System), E2E và UAT **không nằm trong repo này**. Chúng phải chạy trên frontend của bản nộp.

## 1. Số tối thiểu: Commitment so với công thức mới

| Nguồn | Công thức | Số |
| --- | --- | --- |
| BM04 (09/11) | Feature ≥ 3/feature + E2E + transition + NFR | **77** (56 trong CI) |
| Trang Testing (30/11) | 15 × 7 + 4 WF + 22 transition (6 + 8 + 6 + 2 của BM04 §6) + 6 NFR | **137** |

Theo công thức: Unit 45, API integration 30 + 22 transition, System 30 + 6 NFR, E2E 4, UAT 8 kịch bản (không tính).
Trang Testing ghi rằng con số Commitment không được thấp hơn công thức. Vì vậy cần **hỏi GVHD** nên báo cáo theo con số nào. An toàn
nhất là đếm đủ 137 vì backend đã có đủ test cho phần Unit/API; còn thiếu là System, E2E và NFR.

## 2. Test hiện có theo F-xx (backend)

| F | Tính năng | Owner | Component | Integration | Tổng |
| --- | --- | --- | --: | --: | --: |
| F-01 | Browse catalogue, one-bowl order | Bắc | 3 | 24 | 27 |
| F-02 | Pay by VietQR (payOS) | Bắc | 43 | 95 | 138 |
| F-03 | Automatic dispensing | Hoài | 6 | 26 | 32 |
| F-04 | Failed dispense and manual refund | Hoài | 0 | 38 | 38 |
| F-05 | Restock and expiry control | Nam | 0 | 40 | 40 |
| F-06 | Cold-chain monitoring, Maintenance Mode | Bình | 0 | 16 | 16 |
| F-07 | Alerts | Bắc | 0 | 9 | 9 |
| F-08 | Administration and access control | Nam | 30 | 154 | 184 |
| F-09 | Sales analytics and export | Nam | 0 | 14 | 14 |
| F-10 | Near-expiry discount | Bắc | 7 | 6 | 13 |
| F-11 | Permission-based access control | Bắc | 9 | 12 | 21 |
| F-12 | Restock work orders | Bắc | 0 | 33 | 33 |
| F-13 | Scheduled maintenance | Bắc | 2 | 8 | 10 |
| F-14 | Machine health check, notification | Bắc | 2 | 15 | 17 |
| F-15 | Customer incident report | Nam / Bắc | 0 | 22 | 22 |
| — | Không thuộc F nào (schema, migration, contract/Swagger, cấu hình chung) | | 11 | 70 | 81 |
| | **Tổng** | | **113** | **582** | **695** |

Số lần chạy JUnit (943) lớn hơn số method (692) vì có test tham số hoá. Workbook nên đếm **theo method** (mỗi method = 1 TC,
trùng lớp tương đương thì gộp).

## 3. Gán test vào 7 ô của mỗi F (3 unit + 2 API + 2 system)

N, B, A = normal, boundary, abnormal. "API thay unit" là ô unit được lấp bằng API test, vì quy tắc nằm ở tầng API. Trang Testing cho phép
làm vậy ("tổng số không đổi"), nhưng phải ghi level **Integration** và nói rõ lý do trong Report 5 §1.2.

| F | Unit N | Unit B | Unit A | API: dữ liệu sai | API: không đủ quyền |
| --- | --- | --- | --- | --- | --- |
| F-01 | *API thay unit:* `OrderCreationIntegrationTest.choosesTheSlotWhoseHeadExpiresFirstThenLoadedAtThenSlotCode` | *API:* `OrderConcurrencyIntegrationTest.twoConcurrentOrdersForTheLastBowlYieldExactlyOneCreatedAndOneConflict` | *API:* `OrderCreationIntegrationTest.validatesTheRequestStrictly` | `OrderCreationIntegrationTest.rejectsUnknownInactiveProductsAndMachinesThatAreNotActive` | `OrderCreationIntegrationTest.orderCodesAreUniqueAndKioskCannotReadOrOrderForAnotherMachine` |
| F-02 | `PayOsSignatureTest.hmacMatchesTheRfc4231TestVectorsAndIsLowercaseHex` | `PayOsGatewayTest.onlyExactPositiveWholeVndAmountsWithinTheBoundAreSupported` | `PayOsWebhookTest.rejectsAnyAlteredField` | `PaymentWebhookEndpointIntegrationTest.invalidOrMissingSignaturesAreRejectedWith401AndChangeNothing` | `PaymentManagementIntegrationTest.onlyAdminMayUsePaymentsApiAndNoWriteOrStatusOperationExists` |
| F-03 | *API:* `DispenseFlowIntegrationTest.acceptedThenCompletedSellsTheBowlAndCompletesTheOrderOnce` | *API:* `DispenseFlowIntegrationTest.severalBowlsSellTheOrderedBowlOnlyAndPutTheMachineInMaintenance` | *API:* `DispenseFlowIntegrationTest.theResultTimeoutCountsFromTheFirstDeliveryAndResendsDoNotMoveIt` | `DispenseFlowIntegrationTest.rejectedInvalidCommandReturnsTheBowlAndLeavesTheMachineAlone` | `MqttHealthEndToEndTest.theAclKeepsAMachineOnItsOwnTopics` (máy chỉ dùng topic của mình) |
| F-04 | *API:* `RefundIntegrationTest.aFailedDispenseRefundsPaymentAndOrderWithOneAuditRow` | *API:* `RefundIntegrationTest.concurrentRefundsOfOnePaymentOrOneTransferLetExactlyOneSucceed` | *API:* `RefundIntegrationTest.aSecondRefundAndAReusedTransferReferenceAreRefused` | `RefundIntegrationTest.invalidBodiesAreRejected` | `RefundIntegrationTest.staffAnonymousAndKioskKeysHaveNoAccess` |
| F-05 | *API:* `InventoryManagementIntegrationTest.bothRolesLoadExactlyNItemsAndPerItemActorStatusLocationHistoryWithoutChangingBatch` | *API:* `ProductBatchManagementIntegrationTest.dateRulesCompareInstantsAndRejectBoundaryBeforeAndAfterMicrosecondNormalization` | *API:* `InventoryManagementIntegrationTest.removalReasonRequiredBoundedAndUnknownActorRejected` | `InventoryManagementIntegrationTest.missingBatchSlotAndInactiveExpiredStatesRejectWithoutWrites` | `InventoryManagementIntegrationTest.currentJwtRolesAndAccountStatusGuardAllOperationsBeforeValidation` |
| F-06 | *API:* `AlertIntegrationTest.temperatureBreachAfterTheGraceIsCriticalAndStopsTheMachineAndBackInRangeResolvesIt` | *API:* `MachineHealthIntegrationTest.edgeValuesAreAcceptedAndRepeatsAndFastReadingsAreDropped` | *API:* `AlertIntegrationTest.lowTemperatureInRangeStaleReadingsAndASensorFault` | `MachineHealthIntegrationTest.invalidTelemetryIsDroppedAndTouchesNothing` | `MachineHealthIntegrationTest.readApisNeedMachineRead` |
| F-07 | *API:* `AlertIntegrationTest.lowStockAndExpiryFollowTheSlotContents` | *API:* `AlertIntegrationTest.concurrentManualAndSystemResolutionResolveOnce` | *API:* `AlertIntegrationTest.alertListFiltersSortsAndPagesAndTransitionsAreGuarded` | `AlertIntegrationTest.invalidAlertActionsAreRejectedAndChangeNothing` (mới) | `AlertIntegrationTest.alertApisNeedTheAlertPermissions` (mới) |
| F-08 | `JwtServiceTest` (token hợp lệ) | `AccountCredentialPolicyTest` (mật khẩu 12 / 72 byte) | `JwtAuthenticationFilterTest` (token sai / hết hạn) | `UserManagementIntegrationTest` (validation) | `AuthorizationIntegrationTest.staffCanAccessStaffAndSharedButAdminOnlyReturnsSafe403` |
| F-09 | *API:* `SalesReportIntegrationTest.summaryFollowsTheDefinitions` | *API:* `SalesReportIntegrationTest.seriesAreZeroFilledInTheBusinessZone` | *API:* `SalesReportIntegrationTest.refundsLandInTheirOwnPeriodAndUndeliveredOrdersAreNeverSales` | `SalesReportIntegrationTest.machineAndProductFiltersAndValidation` | `SalesReportIntegrationTest.staffAnonymousAndKiosksHaveNoAccessToReports` |
| F-10 | `NearExpiryPricingRuleTest.aBowlExpiringTodayCostsTheDiscountRoundedDownToWholeDong` | `NearExpiryPricingRuleTest.theDayBoundaryIsTheBusinessZoneNotUtc` | `NearExpiryPricingRuleTest.percentsOutsideOneToNinetyAreNotASetting` | `NearExpiryPricingIntegrationTest.theSchemaGuardsTheSettingAndThePriceSnapshots` | `NearExpiryPricingIntegrationTest.adminChangesTheSettingStaffReadsItAndEveryChangeIsAudited` |
| F-11 | `AuthorityMappingTest.permissionCodesOfAllRolesAreAddedToTheRoleAuthoritiesDeduplicated` | `AuthorityMappingTest.userWithoutRolesDoesNotReceiveAnyInventedAuthority` | `AuthorityMappingTest.roleMappingDoesNotBypassExistingAccountStatus` | `RolePermissionApiIntegrationTest.unknownDuplicateAndMalformedRequestsAreRejected` | `RolePermissionApiIntegrationTest.missingRoleIs404AndOnlyPermissionManagersMayCallTheApis` |
| F-12 | *API:* `WorkOrderIntegrationTest.theLifecycleFromCreationToCompletionWithOneEventPerAction` | *API:* `RestockIntegrationTest.theAssigneeLoadsAgainstALineWithFifoAndExpiryRules` | *API:* `WorkOrderTaskIntegrationTest.aWorkOrderIsSubmittedOnlyWithEveryTaskDoneOrSkipped` | `RestockIntegrationTest.planningValidatesLinesAndCreatesFromSuggestions` | `WorkOrderIntegrationTest.staffSeesOnlyTheirOwnWorkOrdersAndCannotManage` |
| F-13 | `MaintenancePlanDatesTest.theWorkOrderIsDueAtTheLocalDueTime` | `MaintenancePlanDatesTest.theDayBoundaryIsTheBusinessZone` | *API:* `MaintenancePlanIntegrationTest.oneFailingPlanDoesNotStopTheOthers` | `MaintenancePlanIntegrationTest.adminManagesPlansWithAuditStaffReadsAndInputIsValidated` | `MaintenancePlanIntegrationTest.staffAndAnonymousCannotManagePlansAndNothingChanges` (mới) |
| F-14 | `MachineHealthPropertiesTest.defaultsAreSixtyAndOneHundredEightySeconds` | *API:* `AlertIntegrationTest.offlineMachinesGetOneAlertThatResolvesWhenTheyComeBackAndInactiveMachinesAreSkipped` | `MachineHealthPropertiesTest.invalidDurationsFailStartup` | `MachineEventLoggingIntegrationTest.invalidMessagesLeaveNoRowAndUnknownOrMissingEventTypesAreKept` | `MachineEventLoggingIntegrationTest.timelineIsFilteredPagedNewestFirstAndProtected` |
| F-15 | *API:* `CustomerReportIntegrationTest.eachTypeIsAcceptedWithACodeAndOnlyTheAddressHashIsStored` | *API:* `CustomerReportIntegrationTest.theSixthSubmissionPerMinuteFromOneSourceIsLimited` | *API:* `CustomerReportIntegrationTest.anOrderOfAnotherMachineOrOlderThanSevenDaysIsNotFound` | `CustomerReportIntegrationTest.invalidSubmissionsAreRejected` | `CustomerReportIntegrationTest.staffSeesOnlyReportsOfTheirWorkOrdersWithMaskedContact` |

**Kết quả ô Unit + API (75 ô): đủ cả 75.** 72 ô có test từ trước, 3 ô vừa viết thêm (F-07 dữ liệu sai, F-07 không đủ quyền, F-13 không
đủ quyền) và đã qua (`AlertIntegrationTest` 15/15, `MaintenancePlanIntegrationTest` 6/6).
- Ô unit thật sự là Component chỉ có ở F-02, F-08, F-10, F-11, phần lớn F-13 và F-14. Các F còn lại dùng API thay unit.

**Ô System (30 ô, 2 mỗi F)**: cần chạy lại trên frontend của bản nộp. Bộ e2e-real cũ (ADM-/STF-/INV-/CUS-) nằm ở repo
`vending-machine-fe`, mà frontend đang được port sang `chore/remove-frontend-ui`. Phải chốt bản FE nộp trước rồi mới chạy vòng mới.

## 4. Acceptance criteria của BM04 lệch với code hiện tại

Cần ghi rõ trong Report 5 (mục 1.5 hoặc 3.3), hoặc xin điều chỉnh Commitment:

| F | BM04 ghi | Code hiện tại |
| --- | --- | --- |
| F-03 | Lệnh đã nhận không chạy lại, **ID lưu trong NVS**; SUCCESS cần **đúng 1** lần đếm IR | Firmware 0.4.0 giữ 16 ID trong RAM, lưu NVS vẫn FIRMWARE_PENDING (contract §7). ≥ 1 lần đếm là SUCCESS; > 1 thì thêm MULTIPLE_BOWLS_DETECTED và chuyển máy sang MAINTENANCE |
| F-03 / DS-03 | Đường test là station bridge (COM port) | Đã chuyển sang MQTT. Có thể dùng máy ảo `scripts/virtual_machine.py` khi không có phần cứng |
| F-04 | "Staff take out the bowl during machine maintenance" | Từ #89 và #93: chỉ Staff được giao work order IN_PROGRESS, và phải theo task của cột |
| F-06 | Cảm biến nhiệt độ / độ ẩm (FX-10) | #87 đã bỏ độ ẩm, chỉ còn nhiệt độ |
| F-07 | MACHINE_OFFLINE khi "no telemetry" | Tính theo mọi tin nhắn (heartbeat / status / event), ngưỡng 180 s |
| F-12 | Người không được giao: **403** | Trả **404** (ẩn work order), xem `staffSeesOnlyTheirOwnWorkOrdersAndCannotManage` |
| F-13 | Admin hoàn thành thì máy **tự về ACTIVE** | Máy ở lại MAINTENANCE cho tới khi Admin kích hoạt (`startingStopsTheMachineAndOnlyAnAdminReactivatesItAfterwards`); có thêm bước duyệt (#82) |

## 5. State transition (22 theo BM04)

BM04 chỉ ghi số lượng (WF-01: 6, WF-02: 8, WF-03: 6, WF-04: 2), không liệt kê. Bước tiếp theo: lấy đường trạng thái ở §6 của BM04 (Order,
Payment, Bowl, Command, Machine, Alert, Work order) và đặt mã TR-01…TR-22, mỗi mã gắn với một test hiện có. Hầu hết đã có test, ví dụ
`PaymentLifecycleIntegrationTest`, `DispenseFlowIntegrationTest`, `WorkOrderIntegrationTest.theLifecycleFromCreationToCompletionWithOneEventPerAction`,
`AlertIntegrationTest.alertListFiltersSortsAndPagesAndTransitionsAreGuarded`, `OrderCancelExpiryIntegrationTest`.

## 6. Việc còn lại để đủ số

1. ~~Viết 3 test API còn thiếu (F-07 ×2, F-13 ×1)~~: đã xong, chưa commit.
2. Lập bảng TR-01…TR-22 và gán test cho từng mã.
3. Chốt bản FE nộp; chạy 30 test System (2 mỗi F) và 4 E2E (WF-01…04) trên staging.
4. Đo 6 NFR. Chưa có số đo cho NFR-01, 02, 04, 06; NFR-03 và NFR-05 đã có test tự động (`AuthorizationMatrixIntegrationTest`,
   `OrderConcurrencyIntegrationTest`, `PaymentWebhookRaceIntegrationTest`).
5. Nhập vào sheet Test Cases của workbook: mã F-xx (bỏ FE-xx), Type, Level, Technique, Owner, kết quả theo vòng. Gắn tag bản nộp,
   chạy CI và ghi Test Runs.
