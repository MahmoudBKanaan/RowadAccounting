package com.rowad.shared.api;

import com.rowad.catalog.CatalogItemRequest;
import com.rowad.orders.OrderNumber;
import com.rowad.orders.OrderPreviewRequest;
import com.rowad.shared.validation.ApiInputException;
import com.rowad.shared.validation.CommandHeaders;
import com.rowad.shared.validation.OrderListQuery;
import com.rowad.shared.validation.PhoneNormalizer;
import com.rowad.shared.validation.PageQuery;
import com.rowad.shared.validation.TaskListQuery;
import jakarta.validation.Validation;
import java.math.BigDecimal;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.multipart.MultipartException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiContractTests {
    private final ObjectMapper json = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS).build();

    @Test
    void taskFiltersAreTypedBoundedAndRejectUnknownControls() {
        TaskListQuery filter = TaskListQuery.parse(Map.of("optionCodes", "FOREX,VINYL_BOARD",
                "myInProgress", "true", "createdFrom", "2026-09-01T00:00:00Z",
                "createdTo", "2026-10-01T00:00:00Z"));
        assertEquals(List.of("FOREX", "VINYL_BOARD"), filter.optionCodes());
        assertTrue(filter.myInProgress());
        assertEquals(25, filter.page().size());
        assertEquals("NOT_COMPLETED", TaskListQuery.parse(Map.of("status", "NOT_COMPLETED"))
                .status());
        assertThrows(ApiInputException.class, () -> TaskListQuery.parse(Map.of(
                "optionCodes", "FOREX,FOREX")));
        assertThrows(ApiInputException.class, () -> TaskListQuery.parse(Map.of(
                "optionCodes", "FOREX');DROP TABLE production_task;--")));
        assertThrows(ApiInputException.class, () -> TaskListQuery.parse(Map.of(
                "myInProgress", "yes")));
        assertThrows(ApiInputException.class, () -> TaskListQuery.parse(Map.of(
                "status", "PAID")));
        assertThrows(ApiInputException.class, () -> TaskListQuery.parse(Map.of(
                "createdFrom", "2026-10-01T00:00:00Z",
                "createdTo", "2026-09-01T00:00:00Z")));
        assertThrows(ApiInputException.class, () -> TaskListQuery.parse(Map.of(
                "orderId", UUID.randomUUID().toString())));
    }

    @Test
    void multipartIoFailureIsAnArabicUnavailableOutcomeNotMalformedSuccess() {
        var result = new ApiExceptionHandler().malformed(
                new MultipartException("parse interrupted", new IOException("disk full")),
                new MockHttpServletRequest());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, result.getStatusCode());
        assertEquals("UPLOAD_STORAGE_UNAVAILABLE", result.getBody().code());
    }

    @Test
    void exactFinancialStringsLeadingZeroesAndUtcTimestampSerialize() {
        var response = new OrderSummaryDto(UUID.fromString("00000000-0000-4000-8000-000000000001"),
                new OrderNumber(0), "PENDING_PAYMENT", new MoneyAmount(new BigDecimal("207.00")),
                new UtcTimestamp(Instant.parse("2026-09-21T21:00:00Z")));
        String body = json.writeValueAsString(response);
        assertTrue(body.contains("\"number\":\"00000000\""), body);
        assertTrue(body.contains("\"grossTotal\":\"207.00\""), body);
        assertTrue(body.contains("\"createdAt\":\"2026-09-21T21:00:00Z\""), body);
        assertEquals("\"2.000\"", json.writeValueAsString(new QuantityAmount(new BigDecimal("2.000"))));
        assertEquals("{\"items\":[],\"page\":0,\"size\":25,\"totalElements\":0}",
                json.writeValueAsString(new ApiPage<>(List.of(), 0, 25, 0)));
    }

    @Test
    void wrongPrimitiveAndDuplicateJsonKeysAreRejected() {
        assertThrows(Exception.class, () -> json.readValue("207.00", MoneyAmount.class));
        assertThrows(Exception.class, () -> json.readValue("{\"a\":1,\"a\":2}", Map.class));
        assertThrows(ApiInputException.class, () -> MoneyAmount.fromJson("207.0"));
        assertThrows(ApiInputException.class, () -> QuantityAmount.fromJson("0.0000"));
    }

    @Test
    void previewAcceptsTwoSelectedLinesWithoutOptionalEditFields() {
        String body = """
                {"pricingMode":"CATALOG","discountPercent":10,"items":[
                  {"catalogItemId":"00000000-0000-4000-8700-000000000001",
                   "catalogVersion":0,"quantity":"2.000"},
                  {"catalogItemId":"00000000-0000-4000-8700-000000000002",
                   "catalogVersion":0,"quantity":"1.000"}]}
                """;
        OrderPreviewRequest request = json.readValue(body, OrderPreviewRequest.class);
        assertEquals(2, request.items().size());
        assertEquals("2.000", request.items().getFirst().quantity().value().toPlainString());
        assertEquals(null, request.items().getFirst().refreshCatalog());
        OrderPreviewRequest edit = json.readValue("""
                {"orderId":"00000000-0000-4000-8700-000000000001","orderVersion":0,
                 "pricingMode":"CATALOG","discountPercent":0,
                 "items":[{"savedLineId":"00000000-0000-4000-8700-000000000002",
                           "catalogItemId":"00000000-0000-4000-8700-000000000001",
                           "quantity":"1.000"}]}
                """, OrderPreviewRequest.class);
        assertEquals(null, edit.items().getFirst().catalogVersion());
    }

    @Test
    void catalogPriceWireContractAcceptsDecimalTextButRejectsJsonNumber() {
        String prefix = "{\"nameAr\":\"صنف اختبار\",\"categoryId\":\"00000000-0000-4000-8000-000000000001\","
                + "\"kind\":\"PRODUCT\",\"unit\":\"قطعة\",\"active\":true,\"grossPrice\":";
        CatalogItemRequest request = json.readValue(prefix + "\"17.25\"}", CatalogItemRequest.class);
        assertEquals(new BigDecimal("17.25"), request.toInput().grossPrice());
        CatalogItemRequest numeric = json.readValue(prefix + "17.25}", CatalogItemRequest.class);
        assertThrows(com.rowad.shared.validation.ApiInputException.class, numeric::toInput);
        assertThrows(Exception.class,
                () -> new CatalogItemRequest("اختبار", UUID.randomUUID(), "PRODUCT",
                        "قطعة", "1e3", true).toInput());
    }

    @Test
    void pageAndSortValidationNeverTurnInputIntoSqlIdentifiers() {
        PageQuery defaults = PageQuery.parse(Map.of());
        assertEquals(0, defaults.page());
        assertEquals(25, defaults.size());
        assertEquals("created_at DESC, id DESC", defaults.orderBySql());
        PageQuery safe = PageQuery.parse(Map.of("sort", "number:asc", "search", "a%' OR 1=1 --"));
        assertEquals("number_value ASC, id ASC", safe.orderBySql());
        assertEquals("%a\\%' OR 1=1 --%", safe.searchLikeParameter());
        assertEquals(HttpStatus.BAD_REQUEST,
                assertThrows(ApiInputException.class, () -> PageQuery.parse(Map.of("page", "1;DROP"))).status());
        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT,
                assertThrows(ApiInputException.class, () -> PageQuery.parse(Map.of("size", "101"))).status());
        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT,
                assertThrows(ApiInputException.class,
                        () -> PageQuery.parse(Map.of("sort", "created_at;DROP:asc"))).status());
        assertEquals(HttpStatus.BAD_REQUEST,
                assertThrows(ApiInputException.class,
                        () -> PageQuery.parse(Map.of("sql", "DELETE"))).status());
        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT,
                assertThrows(ApiInputException.class,
                        () -> PageQuery.parse(Map.of("search", "عميل\u202e"))).status());
        OrderListQuery filtered = OrderListQuery.parse(Map.of("sort", "number:asc",
                "search", "a%' OR 1=1 --", "status", "PAID",
                "createdFrom", "2026-09-21T21:00:00Z"));
        assertEquals("%a\\%' OR 1=1 --%", filtered.bindings().getValue("searchPattern"));
        assertEquals("PAID", filtered.bindings().getValue("statusFilter"));
        assertEquals("0512345678", OrderListQuery.parse(Map.of("customerPhone", "٠٥١٢٣٤٥٦٧٨"))
                .bindings().getValue("phoneFilter"));
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ApiInputException.class,
                () -> OrderListQuery.parse(Map.of("createdFrom", "yesterday"))).status());
        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, assertThrows(ApiInputException.class,
                () -> OrderListQuery.parse(Map.of("status", "PAID' OR true"))).status());
        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, assertThrows(ApiInputException.class,
                () -> OrderListQuery.parse(Map.of("createdFrom", "2026-09-22T00:00:00Z",
                        "createdTo", "2026-09-21T00:00:00Z"))).status());
    }

    @Test
    void requiredHeadersFollowMalformedVersusStaleSplit() {
        assertEquals("command-1", CommandHeaders.idempotencyKey("command-1"));
        assertEquals(0L, CommandHeaders.ifMatchVersion("\"0\""));
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ApiInputException.class,
                () -> CommandHeaders.idempotencyKey("bad key")).status());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ApiInputException.class,
                () -> CommandHeaders.ifMatchVersion("W/\"1\"")).status());
    }

    @Test
    void fieldValidationUsesCodePointsAndApprovedDiscounts() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            var invalid = new OrderCreateRequestDto(null, "0512345678", null, null,
                    "CATALOG", 7, List.of(new OrderItemRequestDto(UUID.randomUUID(), 0L,
                    new QuantityAmount(new BigDecimal("2.000")), null, null)));
            assertTrue(validator.validate(invalid).stream().anyMatch(v ->
                    v.getPropertyPath().toString().equals("discountPercent")));
            var retiredRate = new OrderCreateRequestDto(null, "0512345678", null, null,
                    "CATALOG", 20, invalid.items());
            assertTrue(validator.validate(retiredRate).stream().anyMatch(v ->
                    v.getPropertyPath().toString().equals("discountPercent")));
            assertTrue(validator.validate(invalid).stream().anyMatch(v ->
                    v.getPropertyPath().toString().equals("customerName")));
            var localizedPhone = new OrderCreateRequestDto("عميل", "٠٥١٢٣٤٥٦٧٨", null, null,
                    "CATALOG", 0, invalid.items());
            assertTrue(validator.validate(localizedPhone).isEmpty());
            var missingPhone = new OrderCreateRequestDto("عميل", null, null, null,
                    "CATALOG", 0, invalid.items());
            assertTrue(validator.validate(missingPhone).stream().anyMatch(v ->
                    v.getPropertyPath().toString().equals("customerPhone")));
            assertEquals("0512345678", PhoneNormalizer.normalize(localizedPhone.customerPhone()));
            var task = new TaskCreateRequestDto("😀".repeat(200), null, null, List.of(),
                    List.of(new TaskAttachmentRequestDto(UUID.randomUUID(), "DESIGN")));
            assertTrue(validator.validate(task).isEmpty(), "200 code points must be accepted");
            var unsafe = new TaskCreateRequestDto("مهمة\u202e", null, null, List.of(),
                    List.of(new TaskAttachmentRequestDto(UUID.randomUUID(), "DESIGN")));
            assertFalse(validator.validate(unsafe).isEmpty());
        }
    }

    @Test
    void securityFilterErrorsUseSameArabicShapeAndOpaqueRequestId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/orders");
        request.addHeader("X-Request-Id", "attacker-choice");
        MockHttpServletResponse response = new MockHttpServletResponse();
        ApiSecurityErrors.write(request, response, json, 401, "UNAUTHENTICATED", "يرجى تسجيل الدخول.");
        assertEquals(401, response.getStatus());
        assertEquals(request.getAttribute(RequestIds.ATTRIBUTE), response.getHeader(RequestIds.HEADER));
        assertFalse("attacker-choice".equals(response.getHeader(RequestIds.HEADER)));
        @SuppressWarnings("unchecked")
        Map<String, Object> body = json.readValue(response.getContentAsString(), Map.class);
        assertEquals(Set.of("code", "message", "fieldErrors", "requestId"), body.keySet());
        assertEquals("يرجى تسجيل الدخول.", body.get("message"));
        assertEquals(response.getHeader(RequestIds.HEADER), body.get("requestId"));
    }

    @Test
    void generatedOpenApiMatchesJavaCatalogAndDtoComponents() throws Exception {
        String artifact = Files.readString(Path.of("../docs/openapi.yaml"), StandardCharsets.UTF_8);
        assertEquals(OpenApiCatalog.render(), artifact);
        @SuppressWarnings("unchecked")
        Map<String, Object> document = json.readValue(artifact, Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> paths = (Map<String, Object>) document.get("paths");
        assertTrue(paths.keySet().stream().allMatch(path -> path.startsWith("/api/v1/")));
        assertFalse(paths.keySet().stream().anyMatch(path -> path.contains("actuator")
                || (path.contains("restore") && !path.equals("/api/v1/admin/operations/restore-verify"))
                || path.contains("shell")));
        assertEquals(OpenApiCatalog.routes().stream().map(r -> "/api/v1" + r.path()).distinct().count(),
                paths.size());
        // Appendix C inventory plus thumbnail, uploader capacity, and manager review routes.
        assertEquals(77, OpenApiCatalog.routes().size());
        for (OpenApiCatalog.Route route : OpenApiCatalog.routes()) {
            @SuppressWarnings("unchecked")
            Map<String, Object> methods = (Map<String, Object>) paths.get("/api/v1" + route.path());
            assertNotNull(methods.get(route.method().toLowerCase()));
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> components = (Map<String, Object>) document.get("components");
        @SuppressWarnings("unchecked")
        Map<String, Object> schemas = (Map<String, Object>) components.get("schemas");
        assertEquals(Set.of("code", "message", "fieldErrors", "requestId"), properties(schemas, "ApiError"));
        assertEquals(Set.of("items", "page", "size", "totalElements"), properties(schemas, "ApiPage"));
        assertEquals(Set.of("id", "number", "status", "grossTotal", "createdAt"),
                properties(schemas, "OrderSummaryDto"));
        assertEquals(Set.of("customerName", "customerPhone", "buyerVatNumber", "buyerAddress",
                "pricingMode", "discountPercent", "items", "billingType", "buyerIdType",
                "buyerIdNumber", "buyerStreet", "buyerBuildingNumber", "buyerDistrict",
                "buyerCity", "buyerPostalCode", "buyerCountryCode"),
                properties(schemas, "OrderCreateRequestDto"));
        @SuppressWarnings("unchecked") Map<String, Object> createOrder =
                (Map<String, Object>) schemas.get("OrderCreateRequestDto");
        assertEquals(Set.of("customerName", "customerPhone", "pricingMode", "discountPercent", "items"),
                Set.copyOf((List<String>) createOrder.get("required")));
        @SuppressWarnings("unchecked")
        Map<String, Object> orderItem = (Map<String, Object>) schemas.get("OrderItemRequestDto");
        assertEquals(Set.of("catalogItemId", "catalogVersion", "quantity"),
                Set.copyOf((List<String>) orderItem.get("required")));
        assertEquals(Set.of("legalName", "commercialRegistration", "vatRegistration",
                "address", "phone", "email", "website", "currency", "timeZone",
                "logoAssetId", "logoVersion", "version", "updatedAt"),
                properties(schemas, "CompanySettingsView"));
        assertEquals(Set.of("legalName", "commercialRegistration", "vatRegistration",
                "address", "phone", "email", "website"),
                properties(schemas, "CompanySettingsInput"));
        @SuppressWarnings("unchecked") Map<String, Object> catalogMethods =
                (Map<String, Object>) paths.get("/api/v1/admin/catalog/items");
        @SuppressWarnings("unchecked") Map<String, Object> catalogPost =
                (Map<String, Object>) catalogMethods.get("post");
        assertEquals("implemented", catalogPost.get("x-rowad-implementation"));
        assertTrue(catalogPost.toString().contains("catalog.manage"));
        @SuppressWarnings("unchecked") Map<String, Object> companyMethods =
                (Map<String, Object>) paths.get("/api/v1/admin/company");
        @SuppressWarnings("unchecked") Map<String, Object> companyPut =
                (Map<String, Object>) companyMethods.get("put");
        assertEquals("implemented", companyPut.get("x-rowad-implementation"));
        assertTrue(companyPut.toString().contains("settings.manage"));
        assertTrue(companyPut.toString().contains("If-Match"));
        assertEquals(Set.of("id", "variant", "version", "filename", "checksumSha256",
                "width", "height", "companySettingsVersion"), properties(schemas, "BrandAssetView"));
        @SuppressWarnings("unchecked") Map<String, Object> logoMethods =
                (Map<String, Object>) paths.get("/api/v1/admin/brand-assets");
        @SuppressWarnings("unchecked") Map<String, Object> logoPost =
                (Map<String, Object>) logoMethods.get("post");
        assertEquals("implemented", logoPost.get("x-rowad-implementation"));
        assertTrue(logoPost.toString().contains("settings.manage"));
        assertTrue(logoPost.toString().contains("image/png"));
        assertTrue(logoPost.toString().contains("If-Match"));
        assertFalse(artifact.contains("blocked-owner-decision"));
        assertTrue(artifact.contains("^[0-9]{8}$"));
    }

    @SuppressWarnings("unchecked")
    private static Set<String> properties(Map<String, Object> schemas, String name) {
        Map<String, Object> schema = (Map<String, Object>) schemas.get(name);
        return ((Map<String, Object>) schema.get("properties")).keySet();
    }

    @Test
    void catalogMatchesEveryExecutableBusinessControllerMapping() throws Exception {
        Set<String> executable = new java.util.TreeSet<>();
        @SuppressWarnings("unchecked") Map<String, Object> published = json.readValue(OpenApiCatalog.render(), Map.class);
        Map<?, ?> paths = (Map<?, ?>) published.get("paths");
        try (var files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(p -> p.toString().endsWith("Controller.java")).toList()) {
                String name = Path.of("src/main/java").relativize(file).toString()
                        .replace('\\', '.').replace('/', '.').replaceAll("\\.java$", "");
                Class<?> controller = Class.forName(name, false, getClass().getClassLoader());
                var parent = org.springframework.core.annotation.AnnotatedElementUtils
                        .findMergedAnnotation(controller, org.springframework.web.bind.annotation.RequestMapping.class);
                if (parent == null) continue;
                for (var method : controller.getDeclaredMethods()) {
                    var mapping = org.springframework.core.annotation.AnnotatedElementUtils
                            .findMergedAnnotation(method, org.springframework.web.bind.annotation.RequestMapping.class);
                    if (mapping == null) continue;
                    String[] children = mapping.value().length == 0 ? new String[]{""} : mapping.value();
                    for (String base : parent.value()) for (String child : children) {
                        String path = base + child;
                        if (!path.startsWith("/api/v1/")) continue;
                        assertTrue(mapping.method().length > 0, path);
                        for (var verb : mapping.method()) {
                            assertTrue(executable.add(verb.name() + " " + path), "Duplicate " + path);
                            Map<?, ?> operation = (Map<?, ?>) ((Map<?, ?>) paths.get(path)).get(verb.name().toLowerCase());
                            assertNotNull(operation, verb + " " + path);
                            List<?> documentedParameters = (List<?>) operation.getOrDefault("parameters", null);
                            for (var parameter : method.getParameters()) {
                                if (Map.class.isAssignableFrom(parameter.getType())) continue;
                                var query = parameter.getAnnotation(org.springframework.web.bind.annotation.RequestParam.class);
                                var header = parameter.getAnnotation(org.springframework.web.bind.annotation.RequestHeader.class);
                                if (query == null && header == null) continue;
                                String declared = query != null ? query.value() : header.value();
                                String parameterName = declared.isEmpty() ? parameter.getName() : declared;
                                String location = query != null ? "query" : "header";
                                assertNotNull(documentedParameters, path + " " + parameterName);
                                assertTrue(documentedParameters.stream().anyMatch(p ->
                                        parameterName.equals(((Map<?, ?>) p).get("name"))
                                                && location.equals(((Map<?, ?>) p).get("in"))), path + " " + parameterName);
                            }
                        }
                    }
                }
            }
        }
        Set<String> documented = OpenApiCatalog.routes().stream()
                .map(r -> r.method() + " /api/v1" + r.path())
                .collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new));
        assertEquals(executable, documented);
        assertFalse(documented.contains("GET /api/v1/admin/audit"));
        assertFalse(documented.contains("POST /api/v1/admin/operations/restore-live"));
        assertTrue(documented.contains("POST /api/v1/admin/operations/backup"));
        assertTrue(documented.contains("POST /api/v1/admin/operations/restore-verify"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void releaseApiDescribesInstallmentsTaskLinksAndDocumentOutcomes() throws Exception {
        Map<String, Object> document = json.readValue(OpenApiCatalog.render(), Map.class);
        Map<String, Object> paths = (Map<String, Object>) document.get("paths");
        Map<String, Object> schemas = (Map<String, Object>) ((Map<?, ?>) document.get("components")).get("schemas");
        for (var pair : Map.of("OrderItemRequestDto", OrderItemRequestDto.class,
                "TaskCreateRequestDto", TaskCreateRequestDto.class,
                "TaskUpdateRequest", TaskCreateRequestDto.class,
                "ConfirmedPayment", com.rowad.payments.PaymentService.ConfirmedPayment.class,
                "ConfirmedRefund", com.rowad.payments.RefundService.ConfirmedRefund.class,
                "IssuedInvoice", com.rowad.documents.InvoiceService.IssuedInvoice.class).entrySet()) {
            assertEquals(java.util.Arrays.stream(pair.getValue().getRecordComponents())
                    .map(java.lang.reflect.RecordComponent::getName).collect(java.util.stream.Collectors.toSet()),
                    properties(schemas, pair.getKey()), pair.getKey());
        }
        Map<String, Object> payment = (Map<String, Object>) ((Map<?, ?>) paths.get("/api/v1/orders/{id}/payment")).get("post");
        assertEquals(false, ((Map<?, ?>) payment.get("requestBody")).get("required"));
        assertEquals(List.of("amount"), ((Map<?, ?>) schemas.get("PaymentRequest")).get("required"));
        assertTrue(payment.get("x-rowad-authorization").toString().contains("PARTIALLY_PAID"));
        Map<String, Object> create = (Map<String, Object>) schemas.get("TaskCreateRequestDto");
        assertEquals(Set.of("title", "attachments", "orderId", "orderLineIds", "deliveryHours"),
                Set.copyOf((List<String>) create.get("required")));
        assertEquals(100, ((Map<?, ?>) ((Map<?, ?>) create.get("properties")).get("orderLineIds")).get("maxItems"));
        assertEquals(10, ((Map<?, ?>) ((Map<?, ?>) create.get("properties")).get("attachments")).get("maxItems"));
        Map<String, Object> update = (Map<String, Object>) ((Map<?, ?>) paths.get("/api/v1/tasks/{id}")).get("put");
        assertTrue(update.get("requestBody").toString().contains("#/components/schemas/TaskUpdateRequest"));
        assertEquals(List.of("title", "attachments"), ((Map<?, ?>) schemas.get("TaskUpdateRequest")).get("required"));
        assertEquals(List.of("catalogItemId", "quantity"), ((Map<?, ?>) schemas.get("OrderUpdateLine")).get("required"));
        for (String path : List.of("/api/v1/invoices/{id}/pdf", "/api/v1/receipts/{id}/pdf",
                "/api/v1/orders/{id}/quotation/pdf")) {
            Map<String, Object> operation = (Map<String, Object>) ((Map<?, ?>) paths.get(path)).get("get");
            Map<String, Object> responses = (Map<String, Object>) operation.get("responses");
            assertTrue(((Map<?, ?>) responses.get("200")).get("content").toString().contains("application/pdf"));
            assertTrue(((Map<?, ?>) responses.get("200")).get("headers").toString().contains("no-store"));
            assertNotNull(responses.get("404"));
            assertNotNull(responses.get("409"));
        }
        Map<String, Object> issue = (Map<String, Object>) ((Map<?, ?>) paths.get("/api/v1/orders/{id}/invoice")).get("post");
        Map<String, Object> outcomes = (Map<String, Object>) issue.get("responses");
        assertTrue(outcomes.get("201").toString().contains("#/components/schemas/IssuedInvoice"));
        assertTrue(outcomes.get("200").toString().contains("#/components/schemas/IssuedInvoice"));
    }
}
