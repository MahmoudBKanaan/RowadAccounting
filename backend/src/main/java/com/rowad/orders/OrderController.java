package com.rowad.orders;

import com.rowad.shared.api.OrderCreateRequestDto;
import com.rowad.shared.api.ApiPage;
import com.rowad.shared.commands.CommandResult;
import com.rowad.shared.validation.ApiInputException;
import com.rowad.shared.validation.OrderListQuery;
import com.rowad.shared.validation.CommandHeaders;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.util.MultiValueMap;

@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {
    private final OrderService orders;
    private final OrderQueryService queries;

    public OrderController(OrderService orders, OrderQueryService queries) {
        this.orders = orders;
        this.queries = queries;
    }

    @GetMapping
    public ResponseEntity<ApiPage<OrderQueryService.Summary>> list(
            @RequestParam MultiValueMap<String, String> raw) {
        Map<String, String> single = new LinkedHashMap<>();
        raw.forEach((name, values) -> {
            if (values.size() != 1) throw ApiInputException.malformed("DUPLICATE_FILTER",
                    "لا تكرر معلمة البحث نفسها.");
            single.put(name, values.getFirst());
        });
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(queries.list(OrderListQuery.parse(single)));
    }

    @GetMapping("/{id}")
    public ResponseEntity<OrderQueryService.Detail> detail(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(queries.detail(id));
    }

    @PutMapping("/{id}")
    public ResponseEntity<OrderService.UpdatedOrder> update(@PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String version,
            @Valid @RequestBody OrderUpdateRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(orders.update(id, CommandHeaders.ifMatchVersion(version), request));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String version) {
        orders.delete(id, CommandHeaders.ifMatchVersion(version));
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping
    public ResponseEntity<String> create(@Valid @RequestBody OrderCreateRequestDto request,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        CommandResult result = orders.create(request, key);
        return ResponseEntity.status(result.statusCode())
                .header(HttpHeaders.LOCATION, result.location())
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(result.bodyJson());
    }
}
