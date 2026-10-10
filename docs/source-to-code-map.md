# Current implementation source map

Reconciled 2026-10-04 against the complete frozen rowad.zip working tree.
Authority: latest explicit user instructions, then executable source, then
docs/KNOWLEDGE_BASE.md revision 2.1 as its description. Old proposals do not
override implemented behavior. Source presence is not production acceptance.

## 25.4 Implementation reference index

### S01

- `backend/pom.xml`
- `frontend/package.json`
- `deployment/compose.yaml`

### S02

- `backend/src/main/java/com/rowad/identity/AuthorizationPolicy.java`
- `backend/src/main/java/com/rowad/identity/ImplementedPermissions.java`
- `backend/src/main/java/com/rowad/identity/AdministrationSafetyService.java`
- `backend/src/main/resources/db/migration/V11__initial_seeds.sql`

### S03

- `backend/src/main/java/com/rowad/shared/api/OrderCreateRequestDto.java`
- `backend/src/main/java/com/rowad/orders/OrderUpdateRequest.java`
- `backend/src/main/java/com/rowad/orders/BuyerBilling.java`
- `backend/src/main/java/com/rowad/orders/OrderPolicy.java`

### S04

- `backend/src/main/java/com/rowad/orders/pricing/OrderPricingService.java`
- `backend/src/main/java/com/rowad/orders/pricing/ConfiguredOrderPricing.java`
- `backend/src/main/java/com/rowad/orders/pricing/PricingModeResolver.java`
- `backend/src/test/java/com/rowad/orders/pricing/ConfiguredOrderPricingTests.java`

### S05

- `backend/src/main/java/com/rowad/payments/PaymentService.java`
- `backend/src/main/java/com/rowad/payments/PaymentAllocation.java`
- `backend/src/main/java/com/rowad/payments/RefundRepository.java`
- `backend/src/main/resources/db/migration/V42__partial_order_payments.sql`

### S06

- `backend/src/main/java/com/rowad/documents/OrderQuotationService.java`
- `backend/src/main/java/com/rowad/documents/ReceiptSnapshotFactory.java`
- `backend/src/main/java/com/rowad/documents/DocumentPdfController.java`
- `frontend/src/features/orders/orderPrintDocument.ts`

### S07

- `backend/src/main/java/com/rowad/tasks/TaskDetailController.java`
- `backend/src/main/java/com/rowad/tasks/TaskDraftService.java`
- `backend/src/main/java/com/rowad/tasks/TaskOrderPaymentPolicy.java`
- `backend/src/main/resources/db/migration/V32__retain_order_line_task_claims.sql`
- `backend/src/main/resources/db/migration/V40__task_order_line_resources.sql`
- `backend/src/main/resources/db/migration/V43__require_payment_for_task_order_lines.sql`

### S08

- `backend/src/main/java/com/rowad/tasks/files/UploadPolicy.java`
- `backend/src/main/java/com/rowad/tasks/files/TaskAttachmentService.java`
- `backend/src/main/java/com/rowad/tasks/files/FileCleanupWorker.java`
- `backend/src/main/resources/upload-policy.properties`
- `backend/src/main/resources/application.yaml`

### S09

- `backend/src/main/java/com/rowad/complaints/ComplaintController.java`
- `backend/src/main/java/com/rowad/complaints/ComplaintService.java`
- `backend/src/main/resources/db/migration/V46__require_complaint_decision_reply.sql`

### S10

- `backend/src/main/java/com/rowad/orders/OrderReviewService.java`
- `backend/src/main/resources/db/migration/V35__order_review_workflow.sql`
- `backend/src/main/resources/db/migration/V39__allow_locked_order_review_decisions.sql`

### S11

- `backend/src/main/java/com/rowad/dashboard/DashboardService.java`
- `backend/src/main/java/com/rowad/reporting/ReportQueryDispatcher.java`
- `backend/src/main/java/com/rowad/reporting/CurrentFinancialPositionQuery.java`
- `backend/src/main/java/com/rowad/reporting/ReportRegistry.java`

### S12

- `frontend/src/app/router.tsx`
- `frontend/src/features/orders/PaymentTrackingPage.tsx`
- `frontend/src/shared/events/eventQueryPolicy.ts`
- `backend/src/main/java/com/rowad/notifications/DomainEventWriter.java`

### S13

- `backend/src/main/java/com/rowad/operations/OperationsController.java`
- `backend/src/main/java/com/rowad/operations/BackupCommandService.java`
- `deployment/scripts/backup.ps1`
- `deployment/scripts/Register-BackupSchedule.ps1`

### S14

- `deployment/maintenance-entrypoint.sh`
- `deployment/scripts/Build-RecoveryManifest.ps1`
- `deployment/scripts/Restore-Host.ps1`
- `deployment/scripts/restore-drill.ps1`

### S15

- `deployment/scripts/build.ps1`
- `.github/workflows/ci.yml`
- `docs/release-gate.txt`
- `Start-Rowad.ps1`
- `deployment/scripts/start.ps1`
- `deployment/scripts/setup.ps1`

### S16

- `backend/src/main/resources/db/migration/V11__initial_seeds.sql`
- `backend/src/main/resources/db/migration/V22__workbook_catalogue.sql`
- `backend/src/main/resources/db/migration/V41__acrylic_thickness_options.sql`
- `backend/src/main/java/com/rowad/catalog/CatalogRepository.java`

### S17

- `backend/src/main/java/com/rowad/identity/PasswordService.java`
- `backend/src/main/java/com/rowad/identity/SessionPolicy.java`
- `backend/src/main/java/com/rowad/identity/SecurityConfig.java`
- `backend/src/main/java/com/rowad/shared/commands/CommandOperation.java`

### S18

- `backend/src/main/java/com/rowad/shared/api/OpenApiCatalog.java`
- `backend/src/main/java/com/rowad/shared/api/TaskCreateRequestDto.java`
- `backend/src/main/java/com/rowad/shared/api/TaskAttachmentRequestDto.java`
- `backend/src/main/java/com/rowad/shared/api/OrderItemRequestDto.java`

Historical step-by-step maps are preserved in the frozen upload. Earlier
schema/bootstrap milestones do not describe the current application.
