package com.rowad.shared.api;

import com.rowad.catalog.CatalogService;
import com.rowad.catalog.CompanySettingsService;
import com.rowad.catalog.BrandAssetService;
import com.rowad.complaints.ComplaintService;
import com.rowad.documents.InvoiceService;
import com.rowad.documents.DocumentRenderService;
import com.rowad.identity.AuthController;
import com.rowad.identity.RoleAdminService;
import com.rowad.identity.UserAdminService;
import com.rowad.orders.OrderNumber;
import com.rowad.orders.OrderLineConfiguration;
import com.rowad.orders.OrderDraftResolver;
import com.rowad.orders.OrderPreviewRequest;
import com.rowad.orders.OrderService;
import com.rowad.orders.OrderQueryService;
import com.rowad.orders.OrderReviewService;
import com.rowad.orders.OrderUpdateRequest;
import com.rowad.operations.BackupStatusManifest;
import com.rowad.operations.BackupDiskStatusReader;
import com.rowad.operations.BackupCommandService;
import com.rowad.operations.ClockMonitor;
import com.rowad.operations.HostStatusReader;
import com.rowad.operations.OperationsStatusService;
import com.rowad.operations.OperationalSignals;
import com.rowad.operations.MaintenanceSignals;
import com.rowad.operations.CertificateStatusReader;
import com.rowad.operations.SystemNoticeController;
import com.rowad.payments.PaymentService;
import com.rowad.payments.PaymentController;
import com.rowad.payments.RefundRequest;
import com.rowad.payments.RefundService;
import com.rowad.reporting.ReportExportService;
import com.rowad.reporting.ReportJobService;
import com.rowad.reporting.ReportRegistry;
import com.rowad.tasks.TaskDetailService;
import com.rowad.tasks.TaskDraftService;
import com.rowad.tasks.TaskExecutionService;
import com.rowad.tasks.TaskOrderItemService;
import com.rowad.tasks.TaskQueryService;
import com.rowad.tasks.files.TemporaryUploadService;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.time.Instant;
import tools.jackson.databind.ObjectMapper;

/** Generates docs/openapi.yaml (JSON is valid YAML) from the reviewed route catalog and DTO records. */
public final class OpenApiCatalog {
    private OpenApiCatalog() {}

    public record Route(String method, String path, String guard, int success,
            String response, String state) {}

    private static Route route(String method, String path, String guard, int success, String response) {
        return new Route(method, path, guard, success, response, "planned");
    }

    private static Route implemented(String method, String path, String guard, int success,
            String response) {
        return new Route(method, path, guard, success, response, "implemented");
    }

    public static List<Route> routes() {
        return List.of(
                implemented("GET", "/auth/csrf", "anonymous", 200, "csrf"),
                implemented("POST", "/auth/login", "anonymous", 200, "me"),
                implemented("POST", "/auth/logout", "authenticated; CSRF required", 204, "none"),
                implemented("GET", "/auth/me", "authenticated", 200, "me"),
                implemented("POST", "/auth/change-password", "authenticated; CSRF required", 204, "none"),
                implemented("GET", "/dashboard", "authenticated; current order/task read grants; SQL-scoped", 200, "dashboardView"),
                implemented("PUT", "/dashboard/preferences", "authenticated; CSRF and If-Match; exactly six allowed distinct metrics", 200, "dashboardView"),
                implemented("GET", "/complaints/types", "authenticated; ten fixed Arabic categories", 200, "complaintTypes"),
                implemented("POST", "/complaints", "authenticated; CSRF; optional zero to ten verified uploads; anonymous display choice", 201, "complaintCreated"),
                implemented("GET", "/complaints", "protected SYSTEM_MANAGER membership and complaints.read; server-side filters", 200, "complaintPage"),
                implemented("GET", "/complaints/mine", "authenticated; submitted_by is current account", 200, "complaintPage"),
                implemented("GET", "/complaints/{id}", "creator or protected SYSTEM_MANAGER with complaints.read", 200, "complaintDetail"),
                implemented("POST", "/complaints/{id}/decision", "protected SYSTEM_MANAGER and complaints.read; CSRF; pending only; reply required; version checked", 200, "complaintDetail"),
                implemented("GET", "/complaints/{id}/files/{fileId}", "creator or protected SYSTEM_MANAGER with complaints.read; attached file only", 200, "binary"),
                implemented("GET", "/catalog/items",
                        "active: orders.create, catalog.manage or protected manager; inactive/all: catalog.manage",
                        200, "catalogPage"),
                implemented("GET", "/catalog/categories",
                        "orders.create, catalog.manage or protected manager; active category names only",
                        200, "catalogCategories"),
                implemented("POST", "/orders/preview", "orders.create or eligible own draft update; CSRF; no business write",
                        200, "orderPreview"),
                implemented("GET", "/orders", "orders.read.own or orders.read.all; SQL-scoped", 200, "ordersPage"),
                implemented("POST", "/orders", "orders.create; CSRF and Idempotency-Key; atomic pending order", 201, "createdOrder"),
                implemented("GET", "/orders/{id}", "orders.read.own or orders.read.all; inaccessible ID is 404", 200, "orderDetail"),
                implemented("PUT", "/orders/{id}", "creator and orders.update.own; pending, unissued, no permanent task-line claim, current version", 200, "updatedOrder"),
                implemented("DELETE", "/orders/{id}", "creator and orders.delete.own; pending, unissued, no permanent task-line claim or review history, current version", 204, "none"),
                implemented("GET", "/order-reviews", "protected SYSTEM_MANAGER membership and orders.review; flagged orders only", 200, "reviewPage"),
                implemented("GET", "/order-reviews/{id}", "protected SYSTEM_MANAGER membership and orders.review; flagged order only", 200, "reviewDetail"),
                implemented("POST", "/order-reviews/{id}/decision", "protected SYSTEM_MANAGER membership and orders.review; CSRF and If-Match reviewVersion; ACCEPT or INVESTIGATE", 200, "reviewDetail"),
                implemented("POST", "/orders/{id}/invoice",
                        "invoices.issue.all or invoices.issue.own with original order ownership; CSRF and Idempotency-Key; PENDING_PAYMENT only; one internal invoice per order",
                        201, "issuedInvoice"),
                implemented("POST", "/orders/{id}/payment",
                        "payments.confirm; CSRF and Idempotency-Key; PENDING_PAYMENT or PARTIALLY_PAID; positive exact installment amount no greater than remaining balance; omitted body pays remaining balance",
                        200, "confirmedPayment"),
                implemented("POST", "/orders/{id}/refund",
                        "protected SYSTEM_MANAGER membership and refunds.confirm; CSRF and Idempotency-Key; optional note only; fully paid order; full aggregate of all installments; original payment records retained",
                        200, "confirmedRefund"),
                implemented("GET", "/orders/{id}/quotation/pdf",
                        "documents.print.own or .all; saved pending order only; read-only quotation with no payment state",
                        200, "pdf"),
                implemented("GET", "/invoices/{id}/pdf",
                        "documents.print.own or .all; current session and original order creator rechecked; no issuance", 200, "pdf"),
                implemented("GET", "/receipts/{id}/pdf",
                        "documents.print.own or .all; original installment receipt or final full-order tax-invoice preview with current payment status; no payment mutation", 200, "pdf"),
                implemented("GET", "/invoices/{id}/render",
                        "documents.print.own or .all; SQL-scoped to original order creator", 200, "renderStatus"),
                implemented("POST", "/invoices/{id}/render-retry",
                        "documents.print.own or .all; CSRF; existing invoice/job only; repeat while queued is no-op", 200, "renderStatus"),
                implemented("GET", "/receipts/{id}/render",
                        "documents.print.own or .all; SQL-scoped to original order creator", 200, "renderStatus"),
                implemented("POST", "/receipts/{id}/render-retry",
                        "documents.print.own or .all; CSRF; existing receipt/job only; repeat while queued is no-op", 200, "renderStatus"),
                implemented("GET", "/tasks", "tasks.read.own or tasks.read.all; SQL-scoped distinct tasks", 200, "taskPage"),
                implemented("GET", "/tasks/options", "tasks.create or tasks.update.own; current active labels; saved task labels remain snapshotted", 200, "taskOptions"),
                implemented("GET", "/tasks/eligible-orders", "tasks.create; only own partially or fully paid orders with unclaimed lines", 200, "taskOrderChoices"),
                implemented("GET", "/tasks/order-items", "tasks.create; only saved lines from own partially or fully paid order; commercial amount requires order-read grant", 200, "taskOrderItems"),
                implemented("POST", "/tasks", "tasks.create; one or more unclaimed saved lines from one own partially or fully paid order; CSRF and Idempotency-Key; deliveryHours required; task-wide DESIGN and line-bound attachments; permanent line claims; STAGED uploads finalized atomically", 201, "savedTask"),
                implemented("GET", "/tasks/{id}", "current tasks.read.own/all scope; no storage paths", 200, "taskDetail"),
                implemented("PUT", "/tasks/{id}", "tasks.update.own; creator, CREATED and If-Match version; saved order and ordered line links immutable; deliveryHours optional on update; uploads finalized then task rechecked", 200, "savedTask"),
                implemented("DELETE", "/tasks/{id}", "tasks.delete.own; creator, Created and If-Match version; queued file cleanup", 204, "none"),
                implemented("POST", "/tasks/{id}/start", "tasks.start; CSRF and Idempotency-Key; atomic self claim from session; 409 TASK_ALREADY_STARTED on lost race", 200, "startedTask"),
                implemented("POST", "/tasks/{id}/complete", "tasks.complete.assigned; exact assignee, InProgress, CSRF and Idempotency-Key; no request body", 200, "terminalTask"),
                implemented("POST", "/tasks/{id}/fail", "tasks.fail.assigned; exact assignee, InProgress, CSRF and Idempotency-Key; meaningful failure reason", 200, "terminalTask"),
                implemented("POST", "/uploads", "authenticated; CSRF; one file up to 20000000 actual bytes; two concurrent streams", 201, "stagedUpload"),
                implemented("GET", "/uploads/capacity", "authenticated; Arabic storage warning and reserve admission status", 200, "uploadCapacity"),
                implemented("DELETE", "/uploads/{id}", "authenticated uploader owner; unconsumed staged/failed upload; CSRF", 204, "none"),
                implemented("GET", "/files/{id}/download",
                        "authenticated; current parent-task read scope; attachment and nosniff", 200, "binary"),
                implemented("GET", "/files/{id}/thumbnail",
                        "authenticated; current parent-task read scope; bounded PNG/JPEG raster only", 200, "png"),
                implemented("GET", "/events", "authenticated live session and any orders.read.own/all or tasks.read.own/all grant; current recipient membership and entity read scope checked for replay/live event; Last-Event-ID header takes precedence over after query cursor; ready.highWater distinguishes replay from new sound-eligible events; replay-gap requires authorized refetch; seven-day retention", 200, "sse"),
                implemented("GET", "/reports/{type}", "reports.read delegated grant; eight implemented families; fixed type/filter contract; not restricted to manager membership or own-order visibility", 200, "reportResult"),
                implemented("POST", "/report-jobs", "reports.export delegated grant; CSRF and Idempotency-Key; fixed type and filters; one bounded durable snapshot", 202, "reportJobCreated"),
                implemented("GET", "/report-jobs/{id}", "requester and current reports.export grant; durable progress and expiry", 200, "reportJobStatus"),
                implemented("GET", "/report-jobs/{id}/download", "requester and current reports.export grant; protected 24-hour artifact", 200, "reportArtifact"),
                implemented("GET", "/admin/users", "SYSTEM_MANAGER and users.manage", 200, "userPage"),
                implemented("POST", "/admin/users", "SYSTEM_MANAGER and users.manage and roles.manage", 201, "userResult"),
                implemented("PATCH", "/admin/users/{id}", "SYSTEM_MANAGER and users.manage; roles.manage for role changes", 200, "userResult"),
                implemented("DELETE", "/admin/users/{id}", "SYSTEM_MANAGER and users.manage", 204, "none"),
                implemented("POST", "/admin/users/{id}/reset-password",
                        "SYSTEM_MANAGER and users.manage; CSRF required", 200, "resetCredential"),
                implemented("GET", "/admin/roles", "SYSTEM_MANAGER and roles.manage", 200, "roleViews"),
                implemented("POST", "/admin/roles", "SYSTEM_MANAGER and roles.manage", 201, "roleView"),
                implemented("PUT", "/admin/roles/{id}", "SYSTEM_MANAGER and roles.manage; If-Match", 200, "roleView"),
                implemented("DELETE", "/admin/roles/{id}", "SYSTEM_MANAGER and roles.manage; If-Match", 204, "none"),
                implemented("GET", "/admin/permissions", "SYSTEM_MANAGER and roles.manage; 28 implemented keys", 200, "permissionViews"),
                implemented("POST", "/admin/catalog/items", "catalog.manage; CSRF", 201, "catalogItem"),
                implemented("PUT", "/admin/catalog/items/{id}", "catalog.manage; CSRF and If-Match", 200, "catalogItem"),
                implemented("DELETE", "/admin/catalog/items/{id}", "catalog.manage; CSRF and If-Match", 204, "none"),
                implemented("GET", "/admin/company", "settings.manage", 200, "companySettings"),
                implemented("PUT", "/admin/company", "settings.manage; CSRF and If-Match", 200, "companySettings"),
                implemented("POST", "/admin/brand-assets", "settings.manage; CSRF, approved PNG checksum and If-Match", 201, "brandAsset"),
                implemented("GET", "/admin/brand-assets/{id}", "settings.manage; active image only", 200, "png"),
                implemented("GET", "/admin/operations",
                        "protected SYSTEM_MANAGER membership and operations.read; sanitized status",
                        200, "operationsStatus"),
                implemented("POST", "/admin/operations/backup",
                        "protected SYSTEM_MANAGER membership and operations.read; CSRF; queue one verified backup",
                        202, "backupCommand"),
                implemented("POST", "/admin/operations/restore-verify",
                        "protected SYSTEM_MANAGER membership and operations.read; CSRF; isolated restore verification only",
                        202, "backupCommand"),
                implemented("GET", "/system/notices",
                        "authenticated session; no-store sanitized workstation notices; read-only",
                        200, "systemNotice")
        );
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) result.put((String) pairs[i], pairs[i + 1]);
        return result;
    }

    private static Map<String, Object> ref(String name) {
        return map("$ref", "#/components/schemas/" + name);
    }

    private static Map<String, Object> shape(Class<?> type) {
        if (type == String.class) return map("type", "string");
        if (type == boolean.class || type == Boolean.class) return map("type", "boolean");
        if (type == int.class || type == Integer.class) return map("type", "integer", "format", "int32");
        if (type == long.class || type == Long.class)
            return map("type", "integer", "format", "int64");
        if (type == BigDecimal.class) return map("type", "string",
                "description", "قيمة عشرية دقيقة؛ تُرسل كسلسلة نصية.");
        if (type == UUID.class) return map("type", "string", "format", "uuid");
        if (type == Instant.class) return ref("UtcTimestamp");
        if (type == UserAdminService.UserView.class) return ref("UserView");
        if (type == RoleAdminService.RoleView.class) return ref("RoleView");
        if (type == MoneyAmount.class) return ref("MoneyAmount");
        if (type == QuantityAmount.class) return ref("QuantityAmount");
        if (type == UtcTimestamp.class) return ref("UtcTimestamp");
        if (type == OrderNumber.class) return ref("OrderNumber");
        if (type == OrderLineConfiguration.class) return ref("OrderLineConfiguration");
        if (type == OrderQueryService.InvoiceInfo.class) return ref("OrderInvoiceInfo");
        if (type == OrderQueryService.PaymentInfo.class) return ref("OrderPaymentInfo");
        if (type == OrderQueryService.RefundInfo.class) return ref("OrderRefundInfo");
        if (type == OrderReviewService.Summary.class) return ref("OrderReviewSummary");
        if (type == ComplaintService.Summary.class) return ref("ComplaintSummary");
        if (type == ClockMonitor.Observation.class) return ref("ClockObservation");
        if (type == HostStatusReader.Status.class) return ref("HostStatus");
        if (type == OperationsStatusService.Disk.class) return ref("OperationsDisk");
        if (type == OperationalSignals.Status.class) return ref("OperationalSignals");
        if (type == MaintenanceSignals.Status.class) return ref("MaintenanceSignals");
        if (type == MaintenanceSignals.Queue.class) return ref("MaintenanceQueue");
        if (type == MaintenanceSignals.Expiry.class) return ref("MaintenanceExpiry");
        if (type == MaintenanceSignals.Database.class) return ref("DatabaseMaintenance");
        if (type == OperationalSignals.Jobs.class) return ref("OperationalJobs");
        if (type == OperationalSignals.Logins.class) return ref("OperationalLogins");
        if (type == CertificateStatusReader.Status.class) return ref("CertificateStatus");
        if (type == BackupStatusManifest.Status.class) return ref("BackupStatus");
        if (type == BackupDiskStatusReader.Status.class) return ref("BackupDiskStatus");
        if (type == BackupCommandService.Status.class) return ref("BackupCommandStatus");
        if (Map.class.isAssignableFrom(type)) return map("type", "object",
                "additionalProperties", map("type", "string"));
        if (List.class.isAssignableFrom(type)) return map("type", "array", "items", map("type", "object"));
        throw new IllegalArgumentException("No OpenAPI mapping for " + type);
    }

    private static Map<String, Object> recordSchema(Class<?> type) {
        Map<String, Object> properties = new LinkedHashMap<>();
        for (RecordComponent field : type.getRecordComponents()) {
            properties.put(field.getName(), shape(field.getType()));
        }
        return map("type", "object", "required", List.copyOf(properties.keySet()), "properties", properties,
                "additionalProperties", false);
    }

    private static Map<String, Object> measurementSchema(Class<?> type) {
        Map<String, Object> schema = recordSchema(type);
        @SuppressWarnings("unchecked") Map<String, Object> properties =
                (Map<String, Object>) schema.get("properties");
        for (RecordComponent field : type.getRecordComponents()) {
            if (field.getType() == Long.class || field.getType() == Instant.class || field.getType() == Boolean.class)
                properties.put(field.getName(), map("anyOf",
                        List.of(shape(field.getType()), map("type", "null"))));
        }
        return schema;
    }

    private static Map<String, Object> responseBody(String kind) {
        return switch (kind) {
            case "csrf" -> map("application/json", map("schema", ref("CsrfResponse")));
            case "me" -> map("application/json", map("schema", ref("MeResponse")));
            case "dashboardView" -> map("application/json", map("schema", ref("DashboardView")));
            case "complaintTypes" -> map("application/json", map("schema", map("type", "array",
                    "items", ref("ComplaintType"))));
            case "complaintCreated" -> map("application/json", map("schema", ref("ComplaintCreated")));
            case "complaintPage" -> map("application/json", map("schema", ref("ComplaintPage")));
            case "complaintDetail" -> map("application/json", map("schema", ref("ComplaintDetail")));
            case "userPage" -> map("application/json", map("schema", ref("UserPage")));
            case "catalogPage" -> map("application/json", map("schema", ref("CatalogPage")));
            case "catalogItem" -> map("application/json", map("schema", ref("CatalogItem")));
            case "catalogCategories" -> map("application/json", map("schema", map("type", "array",
                    "items", ref("CatalogCategory"))));
            case "companySettings" -> map("application/json", map("schema", ref("CompanySettingsView")));
            case "brandAsset" -> map("application/json", map("schema", ref("BrandAssetView")));
            case "png" -> map("image/png", map("schema", map("type", "string", "format", "binary")));
            case "userResult" -> map("application/json", map("schema", ref("UserResult")));
            case "roleViews" -> map("application/json", map("schema", map("type", "array",
                    "items", ref("RoleView"))));
            case "roleView" -> map("application/json", map("schema", ref("RoleView")));
            case "permissionViews" -> map("application/json", map("schema", map("type", "array",
                    "items", ref("PermissionView"))));
            case "operationsStatus" -> map("application/json",
                    map("schema", ref("OperationsStatus")));
            case "backupCommand" -> map("application/json",
                    map("schema", ref("BackupCommandStatus")));
            case "systemNotice" -> map("application/json",
                    map("schema", ref("SystemNotice")));
            case "resetCredential" -> map("application/json", map("schema", ref("ResetCredential")));
            case "order" -> map("application/json", map("schema", ref("OrderSummaryDto")));
            case "orderDetail" -> map("application/json", map("schema", ref("OrderDetail")));
            case "reviewPage" -> map("application/json", map("schema", ref("OrderReviewPage")));
            case "reviewDetail" -> map("application/json", map("schema", ref("OrderReviewDetail")));
            case "taskDetail" -> map("application/json", map("schema", ref("TaskDetail")));
            case "taskPage" -> map("application/json", map("schema", ref("TaskPage")));
            case "taskOptions" -> map("application/json", map("schema", map("type", "array",
                    "items", ref("TaskOptionView"))));
            case "taskOrderChoices" -> map("application/json", map("schema", map("type", "array",
                    "items", ref("TaskOrderChoice"))));
            case "taskOrderItems" -> map("application/json", map("schema", map("type", "array",
                    "items", ref("TaskOrderItem"))));
            case "savedTask" -> map("application/json", map("schema", ref("SavedTask")));
            case "startedTask" -> map("application/json", map("schema", ref("StartedTask")));
            case "terminalTask" -> map("application/json", map("schema", ref("TerminalTask")));
            case "updatedOrder" -> map("application/json", map("schema", ref("OrderUpdated")));
            case "createdOrder" -> map("application/json", map("schema", ref("OrderCreated")));
            case "issuedInvoice" -> map("application/json", map("schema", ref("IssuedInvoice")));
            case "confirmedPayment" -> map("application/json", map("schema", ref("ConfirmedPayment")));
            case "confirmedRefund" -> map("application/json", map("schema", ref("ConfirmedRefund")));
            case "renderStatus" -> map("application/json", map("schema", ref("DocumentRenderStatus")));
            case "stagedUpload" -> map("application/json", map("schema", ref("StagedUpload")));
            case "uploadCapacity" -> map("application/json", map("schema", ref("UploadCapacity")));
            case "orderPreview" -> map("application/json", map("schema", ref("OrderPreviewResponse")));
            case "ordersPage" -> map("application/json", map("schema", ref("OrderPage")));
            case "page" -> map("application/json", map("schema", ref("ApiPage")));
            case "reportResult" -> map("application/json", map("schema", ref("ReportResult")));
            case "reportJobCreated" -> map("application/json", map("schema", ref("ReportJobCreated")));
            case "reportJobStatus" -> map("application/json", map("schema", ref("ReportJobStatus")));
            case "reportArtifact" -> map("application/pdf", map("schema", map("type", "string", "format", "binary")),
                    "application/zip", map("schema", map("type", "string", "format", "binary")));
            case "pdf" -> map("application/pdf", map("schema", map("type", "string", "format", "binary")));
            case "binary" -> map("application/octet-stream", map("schema", map("type", "string", "format", "binary")));
            case "sse" -> map("text/event-stream", map("schema", map("type", "string")));
            case "none" -> Map.of();
            default -> map("application/json", map("schema", map("type", "object")));
        };
    }

    private static Map<String, Object> responses(Route route) {
        Map<String, Object> result = new LinkedHashMap<>();
        Map<String, Object> success = map("description", "الاستجابة الناجحة.");
        if (!route.response().equals("none")) success.put("content", responseBody(route.response()));
        if (route.response().equals("pdf") && route.state().equals("implemented")) {
            success.put("headers", map("Cache-Control", map("description", "no-store",
                    "schema", map("type", "string")), "Content-Disposition",
                    map("description", "inline; filename uses the order or document number",
                            "schema", map("type", "string"))));
        }
        result.put(Integer.toString(route.success()), success);
        if (route.method().equals("POST") && route.path().equals("/admin/brand-assets")) {
            result.put("200", map("description", "إعادة طلب الصورة المعتمدة نفسها دون نسخة جديدة.",
                    "content", responseBody(route.response())));
        }
        if (route.method().equals("POST") && route.path().equals("/orders/{id}/invoice")) {
            result.put("200", map("description", "الفاتورة موجودة مسبقاً؛ لم يُخصص رقم جديد.",
                    "content", responseBody(route.response())));
        }
        for (int status : List.of(400, 401, 403, 404, 409, 413, 415, 422, 429, 503)) {
            result.put(Integer.toString(status), map("$ref", "#/components/responses/Error" + status));
        }
        return result;
    }

    private static boolean needsIdempotency(Route route) {
        if (!route.method().equals("POST")) return false;
        return route.path().equals("/orders") || route.path().equals("/tasks")
                || route.path().equals("/report-jobs")
                || route.path().matches("/orders/\\{id\\}/(invoice|payment|refund)")
                || route.path().matches("/tasks/\\{id\\}/(start|complete|fail)");
    }

    private static boolean needsVersion(Route route) {
        return (route.method().equals("POST") && route.path().equals("/admin/brand-assets"))
                || (route.method().equals("POST") && route.path().equals("/order-reviews/{id}/decision"))
                || route.path().equals("/dashboard/preferences")
                || (route.method().equals("PUT") || route.method().equals("DELETE")
                || route.method().equals("PATCH"))
                && (route.path().startsWith("/orders/") || route.path().startsWith("/tasks/")
                || route.path().startsWith("/admin/"));
    }

    private static String requestSchema(Route route) {
        if (route.method().equals("POST") && route.path().equals("/auth/login"))
            return "LoginRequest";
        if (route.method().equals("POST") && route.path().equals("/auth/change-password"))
            return "ChangePasswordRequest";
        if (route.method().equals("PUT") && route.path().equals("/dashboard/preferences"))
            return "DashboardSelection";
        if (route.method().equals("POST") && route.path().equals("/complaints"))
            return "ComplaintCreateRequest";
        if (route.method().equals("POST") && route.path().equals("/complaints/{id}/decision"))
            return "ComplaintDecision";
        if (route.method().equals("POST") && route.path().equals("/admin/users"))
            return "CreateUser";
        if (route.method().equals("PATCH") && route.path().equals("/admin/users/{id}"))
            return "PatchUser";
        if (route.method().equals("POST") && route.path().equals("/admin/roles"))
            return "CreateRole";
        if (route.method().equals("PUT") && route.path().equals("/admin/roles/{id}"))
            return "UpdateRole";
        if (route.method().equals("PUT") && route.path().equals("/admin/company"))
            return "CompanySettingsInput";
        if ((route.method().equals("POST") && route.path().equals("/admin/catalog/items"))
                || (route.method().equals("PUT")
                && route.path().equals("/admin/catalog/items/{id}")))
            return "CatalogItemRequest";
        if (route.method().equals("POST") && route.path().equals("/orders/preview"))
            return "OrderPreviewRequest";
        if (route.method().equals("POST") && route.path().equals("/order-reviews/{id}/decision"))
            return "OrderReviewDecision";
        if (route.method().equals("POST") && route.path().equals("/orders")) {
            return "OrderCreateRequestDto";
        }
        if (route.method().equals("PUT") && route.path().equals("/orders/{id}"))
            return "OrderUpdateRequest";
        if (route.method().equals("POST") && route.path().equals("/orders/{id}/refund"))
            return "RefundRequest";
        if (route.method().equals("POST") && route.path().equals("/orders/{id}/payment"))
            return "PaymentRequest";
        if ((route.method().equals("POST") && route.path().equals("/tasks"))
                || (route.method().equals("PUT") && route.path().equals("/tasks/{id}"))) {
            return route.method().equals("POST") ? "TaskCreateRequestDto" : "TaskUpdateRequest";
        }
        if (route.method().equals("POST") && route.path().equals("/tasks/{id}/fail"))
            return "TaskFailureRequest";
        if (route.method().equals("POST") && route.path().equals("/report-jobs"))
            return "ReportJobRequest";
        return null;
    }

    public static String render() {
        Map<String, Object> paths = new LinkedHashMap<>();
        for (Route route : routes()) {
            String path = "/api/v1" + route.path();
            @SuppressWarnings("unchecked")
            Map<String, Object> methods = (Map<String, Object>) paths.computeIfAbsent(path,
                    ignored -> new LinkedHashMap<String, Object>());
            Map<String, Object> operation = map("operationId", route.method().toLowerCase() + "_"
                            + route.path().replaceAll("[^A-Za-z0-9]+", "_"),
                    "x-rowad-authorization", route.guard(),
                    "x-rowad-implementation", route.state(),
                    "responses", responses(route));
            List<Object> parameters = new java.util.ArrayList<>();
            if (path.contains("{id}")) parameters.add(map("name", "id", "in", "path",
                    "required", true, "schema", map("type", "string", "format", "uuid")));
            if (path.contains("{fileId}")) parameters.add(map("name", "fileId", "in", "path",
                    "required", true, "schema", map("type", "string", "format", "uuid")));
            if (path.contains("{type}")) parameters.add(map("name", "type", "in", "path",
                    "required", true, "schema", map("type", "string", "enum",
                            new ReportRegistry().keys().stream().sorted().toList())));
            if (needsIdempotency(route)) parameters.add(map("name", "Idempotency-Key", "in", "header",
                    "required", true, "schema", map("type", "string", "minLength", 1,
                            "maxLength", 128, "pattern", "^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$")));
            if (needsVersion(route)) parameters.add(map("name", "If-Match", "in", "header",
                    "required", true, "schema", map("type", "string",
                            "pattern", "^\"(0|[1-9][0-9]{0,18})\"$")));
            if (route.method().equals("GET") && (route.path().equals("/orders")
                    || route.path().equals("/complaints") || route.path().equals("/complaints/mine")
                    || route.path().equals("/order-reviews")
                    || route.path().equals("/tasks") || route.path().equals("/catalog/items")
                    || route.path().equals("/reports/{type}")
                    || route.path().equals("/admin/users"))) {
                parameters.add(map("name", "page", "in", "query", "schema",
                        map("type", "integer", "minimum", 0, "default", 0)));
                parameters.add(map("name", "size", "in", "query", "schema",
                        map("type", "integer", "minimum", 1, "maximum", 100,
                                "default", route.path().startsWith("/complaints")
                                        || route.path().equals("/order-reviews") ? 20 : 25)));
            }
            if (route.method().equals("GET") && (route.path().equals("/complaints")
                    || route.path().equals("/complaints/mine"))) {
                parameters.add(map("name", "status", "in", "query", "schema",
                        route.path().equals("/complaints")
                                ? map("type", "string", "default", "PENDING", "enum",
                                        List.of("ALL", "PENDING", "ACCEPTED", "REJECTED"))
                                : map("type", "string", "enum",
                                        List.of("ALL", "PENDING", "ACCEPTED", "REJECTED"))));
                if (route.path().equals("/complaints")) {
                    for (String name : List.of("typeCode", "search", "anonymous", "from", "to"))
                        parameters.add(map("name", name, "in", "query", "schema",
                                map("type", "string")));
                }
            }
            if (route.method().equals("GET") && route.path().equals("/orders")) {
                parameters.add(map("name", "sort", "in", "query", "schema",
                        map("type", "string", "default", "createdAt:desc")));
                parameters.add(map("name", "search", "in", "query", "schema",
                        map("type", "string", "maxLength", 200)));
                parameters.add(map("name", "status", "in", "query", "schema",
                        map("type", "string", "enum", List.of("PENDING_PAYMENT", "PARTIALLY_PAID", "PAID", "REFUNDED"))));
                parameters.add(map("name", "customerPhone", "in", "query", "schema",
                        map("type", "string", "description", "تقبل الأرقام العربية والفارسية؛ تخزن بصيغة 05########")));
                for (String name : List.of("creatorId", "itemId")) parameters.add(map(
                        "name", name, "in", "query", "schema",
                        map("type", "string", "format", "uuid")));
                parameters.add(map("name", "issueState", "in", "query", "schema",
                        map("type", "string", "enum", List.of("ISSUED", "UNISSUED"),
                                "description", "حالة إصدار الفاتورة مستقلة عن الحالة المالية")));
                for (String name : List.of("createdFrom", "createdTo")) parameters.add(map(
                        "name", name, "in", "query", "schema", map("type", "string",
                                "format", "date-time", "description", name.equals("createdTo")
                                        ? "حد نهاية مستبعد بتوقيت UTC" : "حد بداية مشمول بتوقيت UTC")));
            }
            if (route.method().equals("GET") && route.path().equals("/order-reviews")) {
                parameters.add(map("name", "state", "in", "query", "schema", map(
                        "type", "string", "enum", List.of("OPEN", "PENDING", "INVESTIGATING", "ACCEPTED", "ALL"),
                        "default", "OPEN")));
            }
            if (route.method().equals("GET") && route.path().equals("/tasks")) {
                parameters.add(map("name", "sort", "in", "query", "schema",
                        map("type", "string", "default", "createdAt:desc")));
                parameters.add(map("name", "search", "in", "query", "schema",
                        map("type", "string", "maxLength", 200)));
                parameters.add(map("name", "status", "in", "query", "schema",
                        map("type", "string", "enum", List.of(
                                "CREATED", "IN_PROGRESS", "COMPLETED", "FAILED",
                                "NOT_COMPLETED"), "description",
                                "NOT_COMPLETED يعرض كل الحالات باستثناء المكتملة")));
                for (String name : List.of("creatorId", "technicianId")) parameters.add(map(
                        "name", name, "in", "query", "schema",
                        map("type", "string", "format", "uuid")));
                for (String name : List.of("createdFrom", "createdTo")) parameters.add(map(
                        "name", name, "in", "query", "schema", map("type", "string",
                                "format", "date-time", "description", name.equals("createdTo")
                                        ? "حد نهاية مستبعد بتوقيت UTC" : "حد بداية مشمول بتوقيت UTC")));
                parameters.add(map("name", "optionCodes", "in", "query", "schema",
                        map("type", "string", "description",
                                "رموز مفصولة بفاصلة؛ المطابقة لأي خيار، كل مهمة تحتسب مرة واحدة")));
                parameters.add(map("name", "myInProgress", "in", "query", "schema",
                        map("type", "boolean", "default", false,
                                "description", "مهامي قيد التنفيذ؛ المسندة إلى الحساب الحالي فقط")));
                parameters.add(map("name", "deadlinePriority", "in", "query", "schema",
                        map("type", "boolean", "default", false,
                                "description", "ترتيب المهام حسب أقرب مهلة تسليم أولاً")));
            }
            if (route.method().equals("GET") && route.path().equals("/tasks/order-items")) {
                parameters.add(map("name", "orderId", "in", "query", "required", true,
                        "schema", map("type", "string", "format", "uuid")));
            }
            if (route.method().equals("GET") && route.path().equals("/tasks/eligible-orders")) {
                parameters.add(map("name", "search", "in", "query", "schema",
                        map("type", "string", "maxLength", 100)));
            }
            if (route.method().equals("GET") && route.path().equals("/events")) {
                for (String name : List.of("Last-Event-ID", "after")) parameters.add(map("name", name,
                        "in", name.equals("after") ? "query" : "header", "schema",
                        map("type", "string", "pattern", "^[0-9]{1,19}$"), "description",
                        "المؤشر لا يتجاوز highWater؛ Last-Event-ID غير الفارغة تتقدم على after."));
            }
            if (route.method().equals("GET") && route.path().equals("/catalog/items")) {
                parameters.add(map("name", "search", "in", "query", "schema",
                        map("type", "string", "maxLength", 200)));
                parameters.add(map("name", "includeInactive", "in", "query", "schema",
                        map("type", "boolean", "default", false,
                                "description", "يتطلب صلاحية catalog.manage عند إظهار غير النشط")));
                parameters.add(map("name", "status", "in", "query", "schema",
                        map("type", "string", "enum", List.of("active", "inactive", "all"),
                                "description", "غير النشط والكل يتطلبان صلاحية catalog.manage")));
            }
            if (route.method().equals("GET") && route.path().equals("/admin/users")) {
                parameters.add(map("name", "search", "in", "query", "schema",
                        map("type", "string", "maxLength", 200)));
            }
            if (route.method().equals("GET") && route.path().equals("/reports/{type}")) {
                Map<String, Object> reportContracts = new LinkedHashMap<>();
                for (var definition : new ReportRegistry().all()) {
                    reportContracts.put(definition.key(), map("filters", definition.filters().keySet().stream().sorted().toList(),
                            "dateBases", definition.dateBases().keySet().stream().sorted().toList()));
                }
                operation.put("x-rowad-report-contracts", reportContracts);
                for (String name : new ReportRegistry().all().stream().flatMap(d -> d.filters().keySet().stream())
                        .distinct().sorted().toList()) parameters.add(map("name", name, "in", "query",
                        "schema", map("type", "string", "maxLength", 200), "description",
                        "اختياري للتقارير التي تسمح به فقط؛ القيم تتحقق في ReportFilter."));
                parameters.add(map("name", "dateBasis", "in", "query", "schema",
                        map("type", "string", "enum", List.of("creation", "issue", "event", "start", "finish"),
                                "description", "يقبل كل تقرير أسس التاريخ المسجلة له فقط")));
                for (String name : List.of("from", "to")) parameters.add(map("name", name,
                        "in", "query", "schema", map("type", "string", "format", "date",
                                "description", "تاريخ محلي في الرياض؛ النهاية شاملة")));
                operation.put("description", "العائلات الثماني والحقول المسموحة ثابتة في ReportRegistry. "
                        + "يرفض النوع والحقل المجهولان؛ الوصول يتطلب reports.read. "
                        + "سجل الطلبات والمركز المالي الحالي وحركة السداد والاسترداد والمبيعات حسب الموظف "
                        + "والمنتجات والخدمات والضريبة الداخلية ونظرة المهام ونشاط الفنيين تُرجع بيانات فعلية. "
                        + "البيانات المالية تشمل الدفعات دون مضاعفة المبالغ؛ التفويض بالصلاحية لا يتطلب عضوية المدير.");
            }
            if (route.method().equals("POST") && route.path().equals("/admin/brand-assets")) {
                parameters.add(map("name", "variant", "in", "query", "required", true,
                        "schema", map("type", "string", "enum",
                                List.of("FULL_COLOR", "MONOCHROME", "MONOGRAM"))));
                parameters.add(map("name", "filename", "in", "query", "required", true,
                        "schema", map("type", "string", "maxLength", 255)));
            }
            if (route.method().equals("POST") && route.path().equals("/uploads")) {
                operation.put("requestBody", map("required", true, "content", map(
                        "multipart/form-data", map("schema", map("type", "object",
                                "required", List.of("file"), "additionalProperties", false,
                                "properties", map("file", map("type", "string", "format", "binary")))))));
                operation.put("description", "يخزن ملفاً واحداً مؤقتاً على القرص مع حد فعلي 20000000 بايت. "
                        + "لا يربطه بمهمة ولا يتحقق منه نهائياً؛ تنتهي المرحلة بعد 24 ساعة. "
                        + "عند امتلاء مساري الرفع يرجع 429 UPLOAD_BUSY برسالة عربية.");
            }
            if (!parameters.isEmpty()) operation.put("parameters", parameters);
            String requestSchema = requestSchema(route);
            if (requestSchema != null) operation.put("requestBody", map("required",
                    !route.path().equals("/orders/{id}/refund")
                            && !route.path().equals("/orders/{id}/payment"),
                    "content", map("application/json", map("schema", ref(requestSchema)))));
            if (route.method().equals("POST") && route.path().equals("/admin/brand-assets")) {
                operation.put("requestBody", map("required", true, "content", map("image/png",
                        map("schema", map("type", "string", "format", "binary",
                                "description", "ملف PNG ثابت ومحدود بحد أقصى 2000000 بايت")))));
            }
            if (!route.method().equals("GET")) operation.put("x-rowad-csrf-required", true);
            if (route.path().endsWith("/render") || route.path().endsWith("/render-retry")) {
                operation.put("description", "حالة تجهيز ملف المستند الموجود. محاولة واحدة في كل مرة؛ "
                        + "حد أقصى خمس محاولات تلقائية في الدورة، وتأخير 5/30/120/600 ثانية، "
                        + "ومطالبة قابلة للاسترداد بعد 180 ثانية. إعادة المحاولة الصريحة "
                        + "تعيد جدولة المهمة نفسها ولا تنشئ مستنداً أو رقماً جديداً.");
            }
            if (route.path().equals("/orders/{id}/quotation/pdf")) {
                operation.put("description", "عرض سعر PDF من بيانات الطلب المحفوظ غير المسدد. "
                        + "لا يعرض حالة السداد ولا يصدر فاتورة أو يغير الطلب. يتأكد من بقاء "
                        + "الطلب غير مسدد وبنفس النسخة بعد تجهيز الملف.");
            } else if (route.path().equals("/receipts/{id}/pdf")) {
                operation.put("description", "سند قبض للدفعة الجزئية باسم R-########.pdf أو معاينة ضريبية داخلية للطلب كاملاً باسم TI-########.pdf عند الدفعة النهائية، "
                        + "مع حالة السداد الحالية عند كل طباعة. ليست مستنداً ضريبياً مخلصاً أو مبلغاً عنه؛ يبقى النظام الرسمي الخارجي مستخدماً. "
                        + "المورد المخفي أو المفقود 404؛ الملف قيد التجهيز 409 DOCUMENT_PDF_PENDING والفاشل 409 DOCUMENT_PDF_FAILED. لا يسجل سداداً جديداً.");
            } else if (route.path().endsWith("/pdf") && route.state().equals("implemented")) {
                operation.put("description", "قراءة فقط لملف PDF المحفوظ. لا إصدار أو سداد أو "
                        + "تخصيص رقم. غير الموجود أو غير المصرح به يعيد 404؛ "
                        + "الملف قيد التجهيز يعيد 409 DOCUMENT_PDF_PENDING؛ فشل التجهيز "
                        + "يعيد 409 DOCUMENT_PDF_FAILED. كل طلب يعيد فحص الجلسة والصلاحيات.");
            }
            if (route.path().equals("/files/{id}/download")) {
                operation.put("description", "تنزيل الملف الأصلي بترميز اسم آمن وContent-Disposition: attachment "
                        + "وnosniff. يعاد فحص صلاحية قراءة المهمة الأم في كل طلب؛ لا تكشف الروابط "
                        + "القديمة أو المعرّفات المخمنة أي بيانات (404). لا تعرض ملفات PDF أو Adobe أو SVG مضمنة.");
            }
            if (route.path().equals("/files/{id}/thumbnail")) {
                operation.put("description", "معاينة PNG مولدة من PNG/JPEG فقط بعد فحص صلاحية المهمة الأم. "
                        + "حد 20 مليون بكسل مفكوك، ضلع 512 بكسل، خرج 2000000 بايت، عامل واحد، "
                        + "مهلة 5 ثوان. غير المدعوم أو الأكبر يعيد 422 ويمكن تنزيل أصله.");
            }
            if (!route.guard().equals("anonymous")) operation.put("security", List.of(map("sessionCookie", List.of())));
            methods.put(route.method().toLowerCase(), operation);
        }
        Map<String, Object> schemas = new LinkedHashMap<>();
        schemas.put("ApiError", recordSchema(ApiError.class));
        schemas.put("CsrfResponse", recordSchema(AuthController.CsrfResponse.class));
        schemas.put("LoginRequest", recordSchema(AuthController.LoginRequest.class));
        Map<String, Object> changePassword = recordSchema(AuthController.ChangePasswordRequest.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> changePasswordProperties =
                (Map<String, Object>) changePassword.get("properties");
        changePasswordProperties.put("newPassword", map("type", "string", "minLength", 8,
                "maxLength", 128, "description",
                "At least one lowercase letter, one uppercase letter, and one digit; symbols are optional."));
        schemas.put("ChangePasswordRequest", changePassword);
        Map<String, Object> me = recordSchema(AuthController.MeResponse.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> meProperties = (Map<String, Object>) me.get("properties");
        meProperties.put("permissions", map("type", "array", "items", map("type", "string")));
        schemas.put("MeResponse", me);
        Map<String, Object> userView = recordSchema(UserAdminService.UserView.class);
        @SuppressWarnings("unchecked") Map<String, Object> userFields =
                (Map<String, Object>) userView.get("properties");
        userFields.put("roleIds", map("type", "array", "items", map("type", "string", "format", "uuid")));
        schemas.put("UserView", userView);
        Map<String, Object> userPage = recordSchema(UserAdminService.UserPage.class);
        @SuppressWarnings("unchecked") Map<String, Object> userPageFields =
                (Map<String, Object>) userPage.get("properties");
        userPageFields.put("items", map("type", "array", "items", ref("UserView")));
        schemas.put("UserPage", userPage);
        Map<String, Object> userResult = recordSchema(UserAdminService.UserResult.class);
        @SuppressWarnings("unchecked") Map<String, Object> userResultFields =
                (Map<String, Object>) userResult.get("properties");
        userResultFields.put("user", ref("UserView"));
        userResultFields.put("temporaryPassword", map("type", List.of("string", "null"),
                "readOnly", true, "description", "يظهر مرة واحدة فقط عند إنشاء الحساب أو إعادة تفعيله"));
        userResultFields.put("expiresAt", map("anyOf", List.of(ref("UtcTimestamp"), map("type", "null"))));
        schemas.put("UserResult", userResult);
        Map<String, Object> roleView = recordSchema(RoleAdminService.RoleView.class);
        @SuppressWarnings("unchecked") Map<String, Object> roleFields =
                (Map<String, Object>) roleView.get("properties");
        roleFields.put("permissionKeys", map("type", "array", "items", map("type", "string")));
        schemas.put("RoleView", roleView);
        schemas.put("PermissionView", recordSchema(RoleAdminService.PermissionView.class));
        schemas.put("ClockObservation", recordSchema(ClockMonitor.Observation.class));
        schemas.put("HostStatus", recordSchema(HostStatusReader.Status.class));
        schemas.put("OperationsDisk", recordSchema(OperationsStatusService.Disk.class));
        schemas.put("BackupStatus", recordSchema(BackupStatusManifest.Status.class));
        schemas.put("BackupDiskStatus", recordSchema(BackupDiskStatusReader.Status.class));
        schemas.put("BackupCommandStatus", recordSchema(BackupCommandService.Status.class));
        schemas.put("OperationsStatus", recordSchema(OperationsStatusService.Status.class));
        schemas.put("OperationalSignals", recordSchema(OperationalSignals.Status.class));
        schemas.put("MaintenanceSignals", recordSchema(MaintenanceSignals.Status.class));
        schemas.put("MaintenanceQueue", measurementSchema(MaintenanceSignals.Queue.class));
        schemas.put("MaintenanceExpiry", measurementSchema(MaintenanceSignals.Expiry.class));
        schemas.put("DatabaseMaintenance", measurementSchema(MaintenanceSignals.Database.class));
        schemas.put("OperationalJobs", measurementSchema(OperationalSignals.Jobs.class));
        schemas.put("OperationalLogins", measurementSchema(OperationalSignals.Logins.class));
        schemas.put("CertificateStatus", measurementSchema(CertificateStatusReader.Status.class));
        schemas.put("SystemNotice", recordSchema(SystemNoticeController.Notice.class));
        Map<String, Object> catalogItem = recordSchema(CatalogService.ItemView.class);
        @SuppressWarnings("unchecked") Map<String, Object> catalogFields =
                (Map<String, Object>) catalogItem.get("properties");
        catalogFields.put("grossPrice", map("anyOf", List.of(ref("MoneyAmount"), map("type", "null"))));
        catalogFields.put("kind", map("type", "string", "enum", List.of("PRODUCT", "SERVICE")));
        schemas.put("CatalogItem", catalogItem);
        Map<String, Object> catalogPage = recordSchema(ApiPage.class);
        @SuppressWarnings("unchecked") Map<String, Object> catalogPageFields =
                (Map<String, Object>) catalogPage.get("properties");
        catalogPageFields.put("items", map("type", "array", "items", ref("CatalogItem")));
        schemas.put("CatalogPage", catalogPage);
        schemas.put("CatalogCategory", recordSchema(CatalogService.CategoryView.class));
        schemas.put("CatalogItemRequest", map("type", "object", "required", List.of(
                "nameAr", "categoryId", "kind", "unit", "grossPrice", "active"),
                "additionalProperties", false, "properties", map(
                "nameAr", map("type", "string", "maxLength", 200),
                "categoryId", map("type", "string", "format", "uuid"),
                "kind", map("type", "string", "enum", List.of("PRODUCT", "SERVICE")),
                "unit", map("type", "string", "maxLength", 50),
                "grossPrice", map("anyOf", List.of(ref("MoneyAmount"), map("type", "null"))),
                "active", map("type", "boolean"))));
        Map<String, Object> companyView = recordSchema(CompanySettingsService.SettingsView.class);
        @SuppressWarnings("unchecked") Map<String, Object> companyViewFields =
                (Map<String, Object>) companyView.get("properties");
        for (String contact : List.of("phone", "email", "website")) {
            companyViewFields.put(contact, map("type", List.of("string", "null")));
        }
        companyViewFields.put("logoAssetId", map("type", List.of("string", "null"), "format", "uuid"));
        companyViewFields.put("logoVersion", map("type", List.of("integer", "null"), "format", "int32"));
        schemas.put("CompanySettingsView", companyView);
        Map<String, Object> companyInput = recordSchema(CompanySettingsService.SettingsInput.class);
        @SuppressWarnings("unchecked") Map<String, Object> companyInputFields =
                (Map<String, Object>) companyInput.get("properties");
        for (String contact : List.of("phone", "email", "website")) {
            companyInputFields.put(contact, map("type", List.of("string", "null")));
        }
        companyInput.put("required", List.of("legalName", "commercialRegistration",
                "vatRegistration", "address"));
        schemas.put("CompanySettingsInput", companyInput);
        schemas.put("BrandAssetView", recordSchema(BrandAssetService.AssetView.class));
        for (String roleForm : List.of("CreateRole", "UpdateRole")) {
            Map<String, Object> form = recordSchema(roleForm.equals("CreateRole")
                    ? RoleAdminService.CreateRole.class : RoleAdminService.UpdateRole.class);
            @SuppressWarnings("unchecked") Map<String, Object> fields =
                    (Map<String, Object>) form.get("properties");
            fields.put("permissionKeys", map("type", "array", "items", map("type", "string")));
            schemas.put(roleForm, form);
        }
        for (String name : List.of("CreateUser", "PatchUser")) {
            Map<String, Object> form = recordSchema(name.equals("CreateUser")
                    ? UserAdminService.CreateUser.class : UserAdminService.PatchUser.class);
            @SuppressWarnings("unchecked") Map<String, Object> fields =
                    (Map<String, Object>) form.get("properties");
            fields.put("roleIds", map("type", "array", "minItems", 1,
                    "items", map("type", "string", "format", "uuid")));
            if (name.equals("PatchUser")) form.put("required", List.of());
            schemas.put(name, form);
        }
        schemas.put("ResetCredential", map("type", "object", "additionalProperties", false,
                "required", List.of("userId", "temporaryPassword", "expiresAt"),
                "properties", map("userId", map("type", "string", "format", "uuid"),
                        "temporaryPassword", map("type", "string", "readOnly", true,
                                "description", "يعرض مرة واحدة للمدير؛ لا يخزن في المتصفح"),
                        "expiresAt", ref("UtcTimestamp"))));
        schemas.put("MoneyAmount", map("type", "string", "pattern", "^(0|[1-9][0-9]*)\\.[0-9]{2}$",
                "example", "207.00"));
        schemas.put("DashboardMetric", map("type", "object", "additionalProperties", false,
                "required", List.of("key", "label", "description", "unit", "scope", "value"),
                "properties", map("key", map("type", "string"), "label", map("type", "string"),
                        "description", map("type", "string"), "unit", map("type", "string",
                                "enum", List.of("COUNT", "SAR")), "scope", map("type", "string",
                                "enum", List.of("OWN", "ALL")), "value", map("type", "string"))));
        schemas.put("DashboardView", map("type", "object", "additionalProperties", false,
                "required", List.of("availableMetrics", "selectedKeys", "preferencesVersion"),
                "properties", map("availableMetrics", map("type", "array", "items", ref("DashboardMetric")),
                        "selectedKeys", map("type", "array", "items", map("type", "string")),
                        "preferencesVersion", map("type", "integer", "format", "int64"))));
        schemas.put("DashboardSelection", map("type", "object", "additionalProperties", false,
                "required", List.of("metricKeys"), "properties", map("metricKeys", map("type", "array",
                        "minItems", 6, "maxItems", 6, "uniqueItems", true,
                        "items", map("type", "string")))));
        schemas.put("ComplaintType", recordSchema(ComplaintService.TypeView.class));
        Map<String, Object> complaintInput = recordSchema(ComplaintService.CreateRequest.class);
        @SuppressWarnings("unchecked") Map<String, Object> complaintInputFields =
                (Map<String, Object>) complaintInput.get("properties");
        complaintInputFields.put("uploadIds", map("type", "array", "maxItems", 10,
                "uniqueItems", true, "items", map("type", "string", "format", "uuid")));
        complaintInputFields.put("typeCode", map("type", "string", "enum",
                java.util.Arrays.stream(ComplaintService.Type.values()).map(Enum::name).toList()));
        complaintInputFields.put("title", map("type", "string", "minLength", 1, "maxLength", 200));
        complaintInputFields.put("body", map("type", "string", "minLength", 1, "maxLength", 5000));
        schemas.put("ComplaintCreateRequest", complaintInput);
        schemas.put("ComplaintCreated", recordSchema(ComplaintService.Created.class));
        Map<String, Object> complaintDecision = recordSchema(ComplaintService.Decision.class);
        @SuppressWarnings("unchecked") Map<String, Object> complaintDecisionFields =
                (Map<String, Object>) complaintDecision.get("properties");
        complaintDecisionFields.put("status", map("type", "string", "enum", List.of("ACCEPTED", "REJECTED")));
        complaintDecisionFields.put("reply", map("type", "string", "minLength", 1, "maxLength", 2000));
        schemas.put("ComplaintDecision", complaintDecision);
        Map<String, Object> complaintSummary = recordSchema(ComplaintService.Summary.class);
        @SuppressWarnings("unchecked") Map<String, Object> complaintSummaryFields =
                (Map<String, Object>) complaintSummary.get("properties");
        complaintSummaryFields.put("creatorName", map("type", List.of("string", "null")));
        complaintSummaryFields.put("decisionReply", map("type", List.of("string", "null")));
        complaintSummaryFields.put("decidedAt", map("type", List.of("string", "null"), "format", "date-time"));
        complaintSummaryFields.put("status", map("type", "string", "enum", List.of("PENDING", "ACCEPTED", "REJECTED")));
        schemas.put("ComplaintSummary", complaintSummary);
        schemas.put("ComplaintAttachment", recordSchema(ComplaintService.Attachment.class));
        Map<String, Object> complaintDetail = recordSchema(ComplaintService.Detail.class);
        @SuppressWarnings("unchecked") Map<String, Object> complaintDetailFields =
                (Map<String, Object>) complaintDetail.get("properties");
        complaintDetailFields.put("complaint", ref("ComplaintSummary"));
        complaintDetailFields.put("attachments", map("type", "array",
                "items", ref("ComplaintAttachment")));
        schemas.put("ComplaintDetail", complaintDetail);
        Map<String, Object> complaintPage = recordSchema(ApiPage.class);
        @SuppressWarnings("unchecked") Map<String, Object> complaintPageFields =
                (Map<String, Object>) complaintPage.get("properties");
        complaintPageFields.put("items", map("type", "array", "items", ref("ComplaintSummary")));
        schemas.put("ComplaintPage", complaintPage);
        schemas.put("QuantityAmount", map("type", "string", "pattern", "^(0|[1-9][0-9]*)\\.[0-9]{3}$",
                "description", "أكبر من الصفر وحتى 100000.000", "example", "2.000"));
        schemas.put("OrderNumber", map("type", "string", "pattern", "^[0-9]{8}$", "example", "00000000"));
        schemas.put("UtcTimestamp", map("type", "string", "format", "date-time",
                "description", "UTC ISO 8601, Z suffix"));
        schemas.put("OrderSummaryDto", recordSchema(OrderSummaryDto.class));
        Map<String, Object> orderListItem = recordSchema(OrderQueryService.Summary.class);
        @SuppressWarnings("unchecked") Map<String, Object> listFields =
                (Map<String, Object>) orderListItem.get("properties");
        listFields.put("invoiceId", map("type", List.of("string", "null"), "format", "uuid"));
        listFields.put("invoiceNumber", map("type", List.of("string", "null")));
        listFields.put("issuedAt", map("anyOf", List.of(ref("UtcTimestamp"), map("type", "null"))));
        listFields.put("availableActions", map("type", "array",
                "items", ref("OrderActionHint")));
        schemas.put("OrderListItem", orderListItem);
        Map<String, Object> orderDetail = recordSchema(OrderQueryService.Detail.class);
        @SuppressWarnings("unchecked") Map<String, Object> detailFields =
                (Map<String, Object>) orderDetail.get("properties");
        detailFields.put("lines", map("type", "array", "items", ref("OrderSavedLine")));
        detailFields.put("payments", map("type", "array", "items", ref("OrderPaymentInfo")));
        detailFields.put("availableActions", map("type", "array", "items", ref("OrderActionHint")));
        for (String name : List.of("invoice", "payment", "refund")) {
            detailFields.put(name, map("anyOf", List.of(ref("Order" +
                    Character.toUpperCase(name.charAt(0)) + name.substring(1) + "Info"),
                    map("type", "null"))));
        }
        schemas.put("OrderDetail", orderDetail);
        Map<String, Object> reviewSummary = recordSchema(OrderReviewService.Summary.class);
        @SuppressWarnings("unchecked") Map<String, Object> reviewSummaryFields =
                (Map<String, Object>) reviewSummary.get("properties");
        reviewSummaryFields.put("reviewVersion", map("type", "integer", "format", "int64",
                "description", "Increments on commercial order edits and review decisions; unaffected by payment, invoice, or refund updates."));
        schemas.put("OrderReviewSummary", reviewSummary);
        schemas.put("OrderReviewManualLine", recordSchema(OrderReviewService.ManualLine.class));
        schemas.put("OrderReviewHistory", recordSchema(OrderReviewService.History.class));
        Map<String, Object> reviewDetail = recordSchema(OrderReviewService.Detail.class);
        @SuppressWarnings("unchecked") Map<String, Object> reviewDetailFields =
                (Map<String, Object>) reviewDetail.get("properties");
        reviewDetailFields.put("order", ref("OrderReviewSummary"));
        reviewDetailFields.put("manualLines", map("type", "array", "items", ref("OrderReviewManualLine")));
        reviewDetailFields.put("history", map("type", "array", "items", ref("OrderReviewHistory")));
        schemas.put("OrderReviewDetail", reviewDetail);
        schemas.put("OrderReviewDecision", map("type", "object", "additionalProperties", false,
                "required", List.of("action"), "properties", map(
                        "action", map("type", "string", "enum", List.of("ACCEPT", "INVESTIGATE")),
                        "note", map("type", List.of("string", "null"), "maxLength", 2000,
                                "description", "Required for INVESTIGATE"))));
        Map<String, Object> reviewPage = recordSchema(ApiPage.class);
        @SuppressWarnings("unchecked") Map<String, Object> reviewPageFields =
                (Map<String, Object>) reviewPage.get("properties");
        reviewPageFields.put("items", map("type", "array", "items", ref("OrderReviewSummary")));
        schemas.put("OrderReviewPage", reviewPage);
        Map<String, Object> savedLine = recordSchema(OrderQueryService.SavedLine.class);
        @SuppressWarnings("unchecked") Map<String, Object> lineFields =
                (Map<String, Object>) savedLine.get("properties");
        lineFields.put("catalogVersion", map("type", List.of("integer", "null"), "format", "int64"));
        lineFields.put("lengthCm", map("type", List.of("string", "null"), "description",
                "الطول المحفوظ بالسنتيمتر (cm)، حتى ثلاث منازل عشرية."));
        lineFields.put("widthCm", map("type", List.of("string", "null"), "description",
                "العرض المحفوظ بالسنتيمتر (cm)، حتى ثلاث منازل عشرية."));
        schemas.put("OrderSavedLine", savedLine);
        schemas.put("OrderInvoiceInfo", recordSchema(OrderQueryService.InvoiceInfo.class));
        Map<String, Object> paymentInfo = recordSchema(OrderQueryService.PaymentInfo.class);
        @SuppressWarnings("unchecked") Map<String, Object> paymentFields =
                (Map<String, Object>) paymentInfo.get("properties");
        paymentFields.put("receiptId", map("type", List.of("string", "null"), "format", "uuid"));
        paymentFields.put("receiptNumber", map("type", List.of("string", "null")));
        schemas.put("OrderPaymentInfo", paymentInfo);
        schemas.put("OrderRefundInfo", recordSchema(OrderQueryService.RefundInfo.class));
        schemas.put("OrderLineDto", recordSchema(OrderLineDto.class));
        Map<String, Object> lineConfiguration = recordSchema(OrderLineConfiguration.class);
        @SuppressWarnings("unchecked") Map<String, Object> configurationFields =
                (Map<String, Object>) lineConfiguration.get("properties");
        configurationFields.put("lengthCm", map("$ref", "#/components/schemas/QuantityAmount",
                "description", "أدخل الطول بالسنتيمتر (cm)؛ يحوّله الخادم إلى أمتار للتسعير."));
        configurationFields.put("widthCm", map("$ref", "#/components/schemas/QuantityAmount",
                "description", "أدخل العرض بالسنتيمتر (cm)؛ يُستخدم مع الطول لحساب المساحة بالمتر المربع."));
        configurationFields.put("selectedOptionIds", map("type", "array", "maxItems", 3,
                "uniqueItems", true, "items", map("type", "string", "format", "uuid")));
        configurationFields.put("itemCount", map("type", "integer", "minimum", 1, "maximum", 100000));
        configurationFields.put("discountPercent", map("type", List.of("integer", "null"),
                "enum", java.util.Arrays.asList(0, 5, 10, null), "description", "الافتراضي صفر؛ السعر اليدوي لا يجتمع مع خصم البند."));
        configurationFields.put("manualUnitGross", map("anyOf", List.of(ref("MoneyAmount"), map("type", "null"))));
        for (String dimension : List.of("lengthCm", "widthCm")) {
            configurationFields.put(dimension, map("anyOf", List.of(ref("QuantityAmount"), map("type", "null")),
                    "description", "بالسنتيمتر؛ الطولي يحتاج الطول فقط، والمربع يحتاج الطول والعرض، والعددي دون أبعاد."));
        }
        lineConfiguration.put("required", List.of("itemCount"));
        lineConfiguration.put("description", "مطلوبة لكل بند في مسار التسعير المهيأ؛ الحقول والأبعاد بحسب وحدة الصنف. selectedOptionIds المحذوفة أو null تصبح قائمة فارغة. يتحقق الخادم من الكمية والأسعار والخيارات.");
        schemas.put("OrderLineConfiguration", lineConfiguration);
        Map<String, Object> orderCreate = recordSchema(OrderCreateRequestDto.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> orderCreateProperties = (Map<String, Object>) orderCreate.get("properties");
        orderCreateProperties.put("items", map("type", "array", "minItems", 1, "maxItems", 100,
                "items", ref("OrderItemRequestDto")));
        orderCreateProperties.put("pricingMode", map("type", "string", "enum", List.of("CATALOG", "MANUAL")));
        orderCreateProperties.put("billingType", map("type", List.of("string", "null"), "enum",
                java.util.Arrays.asList("CUSTOMER", "COMPANY", null), "description",
                "الشركة تتطلب تعريف المشتري وعنواناً سعودياً مفصلاً. الحذف أو null يستخدم CUSTOMER للتوافق؛ بيانات العميل مطلوبة في الحالتين."));
        orderCreateProperties.put("buyerIdType", map("anyOf", List.of(
                map("type", "string", "enum", List.of("VAT", "TIN", "CRN", "MOM",
                        "MLS", "700", "SAG", "NAT", "GCC", "IQA", "PAS", "OTH")),
                map("type", "null"))));
        orderCreateProperties.put("discountPercent", map("type", "integer", "enum", List.of(0, 5, 10)));
        orderCreateProperties.put("customerName", map("type", "string", "minLength", 1, "maxLength", 200,
                "description", "مطلوب لجميع أنواع الفواتير؛ اسم الشركة القانوني عند اختيار COMPANY."));
        orderCreateProperties.put("customerPhone", map("type", "string", "minLength", 1,
                "description", "مطلوب لجميع أنواع الفواتير؛ تقبل الأرقام العربية والفارسية وتخزن بصيغة 05########."));
        for (String field : List.of("buyerVatNumber", "buyerAddress", "buyerIdNumber",
                "buyerStreet", "buyerBuildingNumber", "buyerDistrict", "buyerCity",
                "buyerPostalCode", "buyerCountryCode")) {
            orderCreateProperties.put(field, map("type", List.of("string", "null")));
        }
        orderCreate.put("required", List.of("customerName", "customerPhone", "pricingMode",
                "discountPercent", "items"));
        orderCreate.put("description", "لا يقبل هوية المنشئ أو الرقم أو الحالة أو الإجماليات من العميل. COMPANY يتطلب buyerStreet وbuyerBuildingNumber (4 أرقام) وbuyerDistrict وbuyerCity وbuyerPostalCode (5 أرقام). buyerCountryCode الافتراضي SA. VAT يتطلب buyerVatNumber من 15 رقماً يبدأ وينتهي بـ3؛ الأنواع الأخرى تتطلب buyerIdNumber. buyerAddress حقل توافق؛ عنوان الشركة مشتق من التفاصيل.");
        schemas.put("OrderCreateRequestDto", orderCreate);
        Map<String, Object> orderItem = recordSchema(OrderItemRequestDto.class);
        @SuppressWarnings("unchecked") Map<String, Object> itemFields = (Map<String, Object>) orderItem.get("properties");
        itemFields.put("configuration", map("anyOf", List.of(ref("OrderLineConfiguration"), map("type", "null"))));
        itemFields.put("unitPriceGross", map("anyOf", List.of(ref("MoneyAmount"), map("type", "null"))));
        itemFields.put("note", map("type", List.of("string", "null"), "maxLength", 500));
        orderItem.put("required", List.of("catalogItemId", "catalogVersion", "quantity"));
        orderItem.put("description", "configuration اختيارية في DTO للتوافق، لكنها مطلوبة لكل بند عند استعمال التسعير المهيأ؛ لا تخلط البنود المهيأة وغير المهيأة. unitPriceGross لمسار MANUAL القديم؛ manualUnitGross داخل configuration للسعر اليدوي المهيأ.");
        schemas.put("OrderItemRequestDto", orderItem);
        Map<String, Object> orderUpdate = recordSchema(OrderUpdateRequest.class);
        @SuppressWarnings("unchecked") Map<String, Object> updateFields =
                (Map<String, Object>) orderUpdate.get("properties");
        updateFields.put("items", map("type", "array", "minItems", 1, "maxItems", 100,
                "items", ref("OrderUpdateLine")));
        updateFields.put("pricingMode", map("type", "string", "enum", List.of("CATALOG", "MANUAL")));
        updateFields.put("billingType", orderCreateProperties.get("billingType"));
        updateFields.put("buyerIdType", orderCreateProperties.get("buyerIdType"));
        updateFields.put("discountPercent", map("type", "integer", "enum", List.of(0, 5, 10)));
        updateFields.put("customerName", orderCreateProperties.get("customerName"));
        updateFields.put("customerPhone", orderCreateProperties.get("customerPhone"));
        for (String field : List.of("buyerVatNumber", "buyerAddress", "buyerIdNumber",
                "buyerStreet", "buyerBuildingNumber", "buyerDistrict", "buyerCity",
                "buyerPostalCode", "buyerCountryCode")) {
            updateFields.put(field, orderCreateProperties.get(field));
        }
        orderUpdate.put("required", List.of("customerName", "customerPhone", "pricingMode",
                "discountPercent", "items"));
        orderUpdate.put("description", orderCreate.get("description"));
        schemas.put("OrderUpdateRequest", orderUpdate);
        Map<String, Object> updateLine = recordSchema(OrderUpdateRequest.Line.class);
        @SuppressWarnings("unchecked") Map<String, Object> updateLineFields =
                (Map<String, Object>) updateLine.get("properties");
        updateLineFields.put("catalogVersion", map("type", List.of("integer", "null"),
                "format", "int64", "description",
                "مطلوبة للبند الجديد أو لتحديث بند محفوظ من الكتالوج صراحةً."));
        updateLineFields.put("savedLineId", map("type", List.of("string", "null"),
                "format", "uuid", "description",
                "معرّف البند المحفوظ؛ غيابه يعني بنداً جديداً."));
        updateLineFields.put("unitPriceGross", map("anyOf", List.of(ref("MoneyAmount"),
                map("type", "null")), "description", "سعر يدوي عند وضع MANUAL."));
        updateLineFields.put("configuration", itemFields.get("configuration"));
        updateLineFields.put("note", itemFields.get("note"));
        updateLineFields.put("refreshCatalog", map("type", "boolean", "default", false,
                "description", "الحذف يستخدم false؛ true يحدث المرجع المحفوظ ويتطلب catalogVersion الحالية."));
        updateLine.put("required", List.of("catalogItemId", "quantity"));
        schemas.put("OrderUpdateLine", updateLine);
        Map<String, Object> updatedOrder = recordSchema(OrderService.UpdatedOrder.class);
        @SuppressWarnings("unchecked") Map<String, Object> updatedFields =
                (Map<String, Object>) updatedOrder.get("properties");
        updatedFields.put("availableActions", map("type", "array",
                "items", ref("OrderActionHint")));
        schemas.put("OrderUpdated", updatedOrder);
        Map<String, Object> createdOrder = recordSchema(OrderService.CreatedOrder.class);
        @SuppressWarnings("unchecked") Map<String, Object> createdFields =
                (Map<String, Object>) createdOrder.get("properties");
        createdFields.put("lines", map("type", "array", "items", ref("OrderCreatedLine")));
        createdFields.put("availableActions", map("type", "array",
                "items", ref("OrderActionHint")));
        schemas.put("OrderCreated", createdOrder);
        Map<String, Object> issuedInvoice = recordSchema(InvoiceService.IssuedInvoice.class);
        issuedInvoice.put("description", "JSON لهوية المستند الداخلي وحالة تجهيز PDF؛ ليست استجابة PDF أو اعتماداً ضريبياً. 201 عند الإنشاء و200 عند وجوده مسبقاً لطلب غير مسدد؛ PENDING لا تعني أن PDF جاهز.");
        schemas.put("IssuedInvoice", issuedInvoice);
        Map<String, Object> confirmedPayment = recordSchema(PaymentService.ConfirmedPayment.class);
        confirmedPayment.put("description", "netAmount وvatAmount وgrossAmount تخص الدفعة الجديدة فقط. totalPaid مجموع الدفعات بعد الأمر وremainingBalance رصيد الطلب المتبقي. receiptId وreceiptNumber لسند هذه الدفعة؛ الدفعة النهائية تختار معاينة داخلية للطلب كاملاً دون تغيير مبالغ الدفعة في JSON.");
        schemas.put("ConfirmedPayment", confirmedPayment);
        Map<String, Object> paymentRequest = recordSchema(PaymentController.PaymentRequest.class);
        paymentRequest.put("required", List.of("amount"));
        paymentRequest.put("description", "الجسم اختياري: عدم إرساله يسدد الرصيد المتبقي. عند إرساله يجب أن يحتوي amount كسلسلة بعشريتين مثل 57.50، أكبر من صفر وحتى الرصيد المتبقي. {} أو amount:null غير صالحين. الأمر يسجل مبلغاً مستلماً خارج التطبيق ولا ينقل المال.");
        schemas.put("PaymentRequest", paymentRequest);
        Map<String, Object> refundRequest = recordSchema(RefundRequest.class);
        @SuppressWarnings("unchecked") Map<String, Object> refundRequestFields =
                (Map<String, Object>) refundRequest.get("properties");
        refundRequestFields.put("note", map("type", List.of("string", "null"),
                "maxLength", 1000, "description", "ملاحظة اختيارية؛ لا يقبل المسار أي مبلغ."));
        refundRequest.put("required", List.of());
        schemas.put("RefundRequest", refundRequest);
        Map<String, Object> confirmedRefund = recordSchema(RefundService.ConfirmedRefund.class);
        @SuppressWarnings("unchecked") Map<String, Object> confirmedRefundFields =
                (Map<String, Object>) confirmedRefund.get("properties");
        confirmedRefundFields.put("note", map("type", List.of("string", "null")));
        confirmedRefund.put("description", "المبالغ هي مجموع جميع دفعات الطلب المسترد بالكامل؛ paymentId مرجع آخر دفعة حسب paid_at ثم id وليس حد مبلغ الاسترداد. يحتفظ بالسداد الأصلي؛ لا نقل أموال ولا مستند ضريبي معتمد.");
        schemas.put("ConfirmedRefund", confirmedRefund);
        Map<String, Object> renderStatus = recordSchema(DocumentRenderService.Status.class);
        @SuppressWarnings("unchecked") Map<String, Object> renderFields =
                (Map<String, Object>) renderStatus.get("properties");
        renderFields.put("documentType", map("type", "string", "enum", List.of("INVOICE", "RECEIPT")));
        renderFields.put("renderState", map("type", "string", "enum", List.of("PENDING", "READY", "FAILED")));
        renderFields.put("jobState", map("type", "string", "enum", List.of("PENDING", "RUNNING", "RETRY", "SUCCEEDED", "FAILED")));
        renderFields.put("nextAttemptAt", map("anyOf", List.of(ref("UtcTimestamp"), map("type", "null"))));
        renderFields.put("maxAutomaticAttempts", map("type", "integer", "format", "int32", "const", 5));
        renderFields.put("message", map("type", "string", "description",
                "عند الإخفاق: تعذر تجهيز ملف الفاتورة، يرجى إعادة المحاولة."));
        schemas.put("DocumentRenderStatus", renderStatus);
        Map<String, Object> stagedUpload = recordSchema(TemporaryUploadService.StagedUpload.class);
        @SuppressWarnings("unchecked") Map<String, Object> stagedFields =
                (Map<String, Object>) stagedUpload.get("properties");
        stagedFields.put("status", map("type", "string", "const", "STAGED"));
        stagedFields.put("byteSize", map("type", "integer", "format", "int64",
                "minimum", 1, "maximum", 20000000));
        schemas.put("StagedUpload", stagedUpload);
        schemas.put("UploadCapacity", map("type", "object", "required",
                List.of("level", "messageAr"), "properties", map(
                        "level", map("type", "string", "enum",
                                List.of("NORMAL", "WARNING", "CRITICAL", "BLOCKED")),
                        "messageAr", map("type", "string"))));
        schemas.put("OrderCreatedLine", recordSchema(OrderService.Line.class));
        schemas.put("OrderActionHint", recordSchema(OrderService.ActionHint.class));
        Map<String, Object> previewRequest = recordSchema(OrderPreviewRequest.class);
        @SuppressWarnings("unchecked") Map<String, Object> previewRequestFields =
                (Map<String, Object>) previewRequest.get("properties");
        previewRequestFields.put("pricingMode", map("type", "string", "enum", List.of("CATALOG", "MANUAL")));
        previewRequestFields.put("discountPercent", map("type", "integer", "enum", List.of(0, 5, 10)));
        previewRequestFields.put("orderId", map("type", "string", "format", "uuid",
                "description", "اختياري لمعاينة تعديل مسودة؛ يُرسل مع orderVersion."));
        previewRequestFields.put("orderVersion", map("type", "integer", "format", "int64",
                "description", "النسخة الحالية للمسودة؛ تُرسل مع orderId."));
        previewRequestFields.put("items", map("type", "array", "minItems", 1, "maxItems", 100,
                "items", ref("OrderPreviewItem")));
        previewRequest.put("required", List.of("pricingMode", "discountPercent", "items"));
        schemas.put("OrderPreviewRequest", previewRequest);
        Map<String, Object> previewItem = recordSchema(OrderPreviewRequest.Item.class);
        @SuppressWarnings("unchecked") Map<String, Object> previewItemFields =
                (Map<String, Object>) previewItem.get("properties");
        previewItemFields.put("catalogVersion", map("type", "integer", "format", "int64",
                "description", "مطلوبة للبند الجديد؛ تُحذف للبند المحفوظ دون تحديث."));
        previewItemFields.put("savedLineId", map("type", "string", "format", "uuid",
                "description", "معرف بند محفوظ لمعاينة تعديل مسودة."));
        previewItemFields.put("refreshCatalog", map("type", "boolean",
                "description", "تحديث صريح لمرجع كتالوج بند محفوظ؛ الافتراضي false."));
        previewItemFields.put("configuration", itemFields.get("configuration"));
        previewItemFields.put("unitPriceGross", itemFields.get("unitPriceGross"));
        previewItem.put("required", List.of("catalogItemId", "quantity"));
        previewItem.put("description", orderItem.get("description"));
        schemas.put("OrderPreviewItem", previewItem);
        Map<String, Object> previewResponse = recordSchema(OrderDraftResolver.PreviewResponse.class);
        @SuppressWarnings("unchecked") Map<String, Object> previewResponseFields =
                (Map<String, Object>) previewResponse.get("properties");
        previewResponseFields.put("lines", map("type", "array", "items", ref("OrderPreviewLine")));
        previewResponseFields.put("pricingMode", map("type", "string", "enum", List.of("CATALOG", "MANUAL")));
        schemas.put("OrderPreviewResponse", previewResponse);
        Map<String, Object> previewLine = recordSchema(OrderDraftResolver.PreviewLine.class);
        @SuppressWarnings("unchecked") Map<String, Object> previewLineFields =
                (Map<String, Object>) previewLine.get("properties");
        previewLineFields.put("lengthCm", map("type", List.of("string", "null"),
                "description", "الطول بالسنتيمتر (cm)، بعد التحقق من التسعير."));
        previewLineFields.put("widthCm", map("type", List.of("string", "null"),
                "description", "العرض بالسنتيمتر (cm)، بعد التحقق من التسعير."));
        schemas.put("OrderPreviewLine", previewLine);
        Map<String, Object> taskCreate = recordSchema(TaskCreateRequestDto.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> taskCreateProperties = (Map<String, Object>) taskCreate.get("properties");
        taskCreateProperties.put("applicationOptions", map("type", List.of("array", "null"), "items", map("type", "string")));
        taskCreateProperties.put("title", map("type", "string", "minLength", 1, "maxLength", 200));
        taskCreateProperties.put("description", map("type", List.of("string", "null"), "maxLength", 5000));
        taskCreateProperties.put("conditions", map("type", List.of("string", "null"), "maxLength", 2000));
        taskCreateProperties.put("lineOptions", map("type", List.of("array", "null"),
                "items", ref("TaskLineOptionRequestDto")));
        taskCreateProperties.put("attachments", map("type", "array", "minItems", 1, "maxItems", 10,
                "items", ref("TaskAttachmentRequestDto")));
        taskCreateProperties.put("orderLineIds", map("type", "array", "minItems", 1, "maxItems", 100,
                "uniqueItems", true, "items", map("type", "string", "format", "uuid")));
        taskCreateProperties.put("deliveryHours", map("type", "integer", "minimum", 1,
                "maximum", 8760, "description", "عدد الساعات من وقت إنشاء المهمة حتى التسليم"));
        taskCreate.put("required", List.of("title", "attachments", "orderId", "orderLineIds",
                "deliveryHours"));
        taskCreate.put("description", "الإنشاء الحالي يتطلب orderId و1–100 orderLineIds محفوظة ومختلفة وdeliveryHours من 1 إلى 8760. الطلب من إنشاء المستخدم ومسدد جزئياً أو كلياً، وبنوده لم تستخدم سابقاً. applicationOptions محذوفة أو فارغة؛ الخيارات الحالية عبر lineOptions. لكل مرفق جديد orderLineId محدد، وDESIGN واحد على الأقل على مستوى المهمة كلها. حذف المهمة لا يحرر المطالبات الدائمة.");
        schemas.put("TaskCreateRequestDto", taskCreate);
        Map<String, Object> taskUpdate = new LinkedHashMap<>(taskCreate);
        taskUpdate.put("required", List.of("title", "attachments"));
        taskUpdate.put("description", "نفس حقول الإنشاء. أعد إرسال orderId وorderLineIds المحفوظة وبترتيبها للمهمة المرتبطة؛ الروابط لا تتغير. deliveryHours اختيارية/nullable وتحافظ على المهلة الحالية عند حذفها. المهلة من وقت إنشاء المهمة الأصلي. المهمة القديمة غير المرتبطة تبقى قابلة للتعديل دون إضافة روابط. الموارد العامة القديمة تحفظ فقط؛ الملفات والخيارات الجديدة ترتبط ببند.");
        Map<String, Object> taskUpdateProperties = new LinkedHashMap<>(taskCreateProperties);
        taskUpdateProperties.put("orderId", map("type", List.of("string", "null"), "format", "uuid"));
        taskUpdateProperties.put("orderLineIds", map("type", List.of("array", "null"), "maxItems", 100,
                "uniqueItems", true, "items", map("type", "string", "format", "uuid")));
        taskUpdateProperties.put("deliveryHours", map("type", List.of("integer", "null"),
                "minimum", 1, "maximum", 8760));
        taskUpdate.put("properties", taskUpdateProperties);
        schemas.put("TaskUpdateRequest", taskUpdate);
        Map<String, Object> taskAttachmentInput = recordSchema(TaskAttachmentRequestDto.class);
        @SuppressWarnings("unchecked") Map<String, Object> taskAttachmentInputFields =
                (Map<String, Object>) taskAttachmentInput.get("properties");
        taskAttachmentInputFields.put("uploadId", map("type", List.of("string", "null"),
                "format", "uuid"));
        taskAttachmentInputFields.put("retainedFileId", map("type", List.of("string", "null"),
                "format", "uuid"));
        taskAttachmentInputFields.put("kind", map("type", "string", "enum", List.of("DESIGN", "MOCKUP")));
        taskAttachmentInputFields.put("position", map("type", "integer", "minimum", 1,
                "maximum", 10));
        taskAttachmentInputFields.put("orderLineId", map("type", List.of("string", "null"),
                "format", "uuid", "description", "بند الطلب الذي يخصه الملف"));
        taskAttachmentInput.put("required", List.of("kind", "position"));
        taskAttachmentInput.put("description", "يجب تقديم uploadId أو retainedFileId فقط؛ "
                + "المرجع المحفوظ مسموح في تعديل المهمة نفسها فقط. الإنشاء الحالي وكل ملف جديد لمهمة مرتبطة يتطلب orderLineId من البنود المحددة؛ المراجع القديمة العامة يمكن حفظها أثناء التعديل. position مميزة بين 1 و10، وتصميم واحد مطلوب عبر المهمة كلها.");
        schemas.put("TaskAttachmentRequestDto", taskAttachmentInput);
        Map<String, Object> taskLineOptionInput = recordSchema(TaskLineOptionRequestDto.class);
        @SuppressWarnings("unchecked") Map<String, Object> taskLineOptionFields =
                (Map<String, Object>) taskLineOptionInput.get("properties");
        taskLineOptionFields.put("optionCodes", map("type", "array", "uniqueItems", true,
                "items", map("type", "string")));
        taskLineOptionInput.put("required", List.of("orderLineId", "optionCodes"));
        schemas.put("TaskLineOptionRequestDto", taskLineOptionInput);
        schemas.put("SavedTask", recordSchema(TaskDraftService.Saved.class));
        schemas.put("StartedTask", recordSchema(TaskExecutionService.Started.class));
        Map<String, Object> terminalTask = recordSchema(TaskExecutionService.Terminal.class);
        @SuppressWarnings("unchecked") Map<String, Object> terminalFields =
                (Map<String, Object>) terminalTask.get("properties");
        terminalFields.put("status", map("type", "string", "enum", List.of("COMPLETED", "FAILED")));
        terminalFields.put("failureReason", map("type", List.of("string", "null")));
        schemas.put("TerminalTask", terminalTask);
        schemas.put("TaskFailureRequest", map("type", "object", "additionalProperties", false,
                "required", List.of("failureReason"), "properties", map("failureReason",
                        map("type", "string", "minLength", 1, "maxLength", 2000))));
        Map<String, Object> taskDetail = recordSchema(TaskDetailService.Detail.class);
        @SuppressWarnings("unchecked") Map<String, Object> taskDetailFields =
                (Map<String, Object>) taskDetail.get("properties");
        taskDetailFields.put("attachments", map("type", "array", "items", ref("TaskAttachmentView")));
        taskDetailFields.put("applicationOptions", map("type", "array", "items", ref("TaskOptionView")));
        taskDetailFields.put("lineOptions", map("type", "array", "items", ref("TaskLineOptionView")));
        taskDetailFields.put("availableActions", map("type", "array",
                "items", ref("TaskActionHint")));
        taskDetailFields.put("items", map("type", "array", "items", ref("TaskOrderItem")));
        taskDetailFields.put("status", map("type", "string", "enum",
                List.of("CREATED", "IN_PROGRESS", "COMPLETED", "FAILED")));
        for (String field : List.of("description", "conditions", "failureReason")) {
            taskDetailFields.put(field, map("type", List.of("string", "null")));
        }
        taskDetailFields.put("assignedTechnicianId", map("anyOf", List.of(
                map("type", "string", "format", "uuid"), map("type", "null"))));
        taskDetailFields.put("technicianName", map("type", List.of("string", "null")));
        taskDetailFields.put("deliveryHours", map("type", List.of("integer", "null"),
                "minimum", 1, "maximum", 8760));
        taskDetailFields.put("deliveryDeadlineAt", map("anyOf", List.of(
                ref("UtcTimestamp"), map("type", "null"))));
        for (String field : List.of("startedAt", "endedAt")) {
            taskDetailFields.put(field, map("anyOf", List.of(ref("UtcTimestamp"), map("type", "null"))));
        }
        schemas.put("TaskDetail", taskDetail);
        schemas.put("TaskOrderChoice", recordSchema(TaskOrderItemService.OrderChoice.class));
        Map<String, Object> taskOrderItem = recordSchema(TaskOrderItemService.Item.class);
        @SuppressWarnings("unchecked") Map<String, Object> taskOrderItemFields =
                (Map<String, Object>) taskOrderItem.get("properties");
        taskOrderItemFields.put("grossAmount", map("type", List.of("string", "null"),
                "pattern", "^(0|[1-9][0-9]*)\\.[0-9]{2}$"));
        schemas.put("TaskOrderItem", taskOrderItem);
        Map<String, Object> taskActionHint = recordSchema(TaskDetailService.ActionHint.class);
        @SuppressWarnings("unchecked") Map<String, Object> taskActionFields =
                (Map<String, Object>) taskActionHint.get("properties");
        taskActionFields.put("reason", map("type", List.of("string", "null")));
        schemas.put("TaskActionHint", taskActionHint);
        schemas.put("TaskOptionView", recordSchema(TaskDetailService.Option.class));
        schemas.put("TaskLineOptionView", recordSchema(TaskDetailService.LineOption.class));
        Map<String, Object> taskAttachmentView = recordSchema(TaskDetailService.Attachment.class);
        @SuppressWarnings("unchecked") Map<String, Object> taskAttachmentFields =
                (Map<String, Object>) taskAttachmentView.get("properties");
        taskAttachmentFields.put("kind", map("type", "string", "enum", List.of("DESIGN", "MOCKUP")));
        taskAttachmentFields.put("orderLineId", map("type", List.of("string", "null"),
                "format", "uuid"));
        schemas.put("TaskAttachmentView", taskAttachmentView);
        Map<String, Object> taskSummary = recordSchema(TaskQueryService.Summary.class);
        @SuppressWarnings("unchecked") Map<String, Object> taskSummaryFields =
                (Map<String, Object>) taskSummary.get("properties");
        taskSummaryFields.put("status", map("type", "string", "enum",
                List.of("CREATED", "IN_PROGRESS", "COMPLETED", "FAILED")));
        taskSummaryFields.put("assignedTechnicianId", map("anyOf", List.of(
                map("type", "string", "format", "uuid"), map("type", "null"))));
        taskSummaryFields.put("technicianName", map("type", List.of("string", "null")));
        taskSummaryFields.put("deliveryHours", map("type", List.of("integer", "null"),
                "minimum", 1, "maximum", 8760));
        taskSummaryFields.put("deliveryDeadlineAt", map("anyOf", List.of(
                ref("UtcTimestamp"), map("type", "null"))));
        for (String field : List.of("startedAt", "endedAt")) {
            taskSummaryFields.put(field, map("anyOf", List.of(
                    ref("UtcTimestamp"), map("type", "null"))));
        }
        schemas.put("TaskSummary", taskSummary);
        Map<String, Object> taskPage = recordSchema(ApiPage.class);
        @SuppressWarnings("unchecked") Map<String, Object> taskPageFields =
                (Map<String, Object>) taskPage.get("properties");
        taskPageFields.put("items", map("type", "array", "items", ref("TaskSummary")));
        schemas.put("TaskPage", taskPage);
        schemas.put("ApiPage", recordSchema(ApiPage.class));
        schemas.put("ReportResult", map("type", "object", "required", List.of("type", "title",
                "columns", "summaries", "rows", "totals", "filterDescription", "dateBasis",
                "dateBasisLabel", "page", "size", "totalElements"), "properties", map(
                "type", map("type", "string"), "title", map("type", "string"),
                "columns", map("type", "array", "items", map("type", "object")),
                "summaries", map("type", "array", "items", map("type", "object")),
                "rows", map("type", "array", "items", map("type", "object")),
                "totals", map("type", "object"), "filterDescription", map("type", "object"),
                "dateBasis", map("type", "string"), "dateBasisLabel", map("type", "string"),
                "page", map("type", "integer"), "size", map("type", "integer"),
                "totalElements", map("type", "integer", "format", "int64"))));
        schemas.put("ReportJobRequest", map("type", "object", "required", List.of("type", "filters"),
                "additionalProperties", false, "description", "نوع من العائلات الثماني وفلاتر نصية بحسب ReportRegistry وReportFilter. page وsize محظورتان في التصدير؛ internal-vat يتطلب dateBasis صريحة.", "properties", map(
                "type", map("type", "string", "enum", List.of("order-register",
                        "current-financial-position", "payment-refund-activity",
                        "sales-by-employee", "products-services", "internal-vat",
                        "task-overview", "technician-activity")),
                "filters", map("type", "object", "additionalProperties", map("type", "string")))));
        schemas.put("ReportJobCreated", recordSchema(ReportExportService.Created.class));
        schemas.put("ReportJobStatus", recordSchema(ReportJobService.Status.class));
        Map<String, Object> orderPage = recordSchema(ApiPage.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> pageProperties = (Map<String, Object>) orderPage.get("properties");
        pageProperties.put("items", map("type", "array", "items", ref("OrderListItem")));
        schemas.put("OrderPage", orderPage);
        Map<String, Object> errorResponses = new LinkedHashMap<>();
        for (int status : List.of(400, 401, 403, 404, 409, 413, 415, 422, 429, 503)) {
            errorResponses.put("Error" + status, map("description", "خطأ موحد بالعربية.",
                    "content", map("application/json", map("schema", ref("ApiError")))));
        }
        Map<String, Object> doc = map("openapi", "3.1.0",
                "info", map("title", "رواد — عقد واجهة البرمجة", "version", "0.7.1",
                        "description", "وصف المسارات والحقول المنفذة في نسخة العمل المرفوعة. الصلاحيات والحالات تتحقق على الخادم؛ إعدادات الشركة تتطلب settings.manage. المستندات داخلية ولا تستبدل نظام الفوترة الرسمي الخارجي."),
                "servers", List.of(map("url", "/")),
                "paths", paths,
                "components", map("securitySchemes", map("sessionCookie", map("type", "apiKey",
                        "in", "cookie", "name", "SESSION")), "schemas", schemas,
                        "responses", errorResponses));
        return new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(doc)
                .replace("\r\n", "\n").replace("\r", "\n") + "\n";
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Pass docs/openapi.yaml output path");
        Files.writeString(Path.of(args[0]), render(), StandardCharsets.UTF_8);
    }
}
