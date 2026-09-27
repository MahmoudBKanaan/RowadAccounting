package com.rowad.orders;

import com.rowad.shared.api.ApiPage;
import com.rowad.shared.validation.CommandHeaders;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/order-reviews")
public class OrderReviewController {
    private final OrderReviewService reviews;

    public OrderReviewController(OrderReviewService reviews) { this.reviews = reviews; }

    @GetMapping
    public ResponseEntity<ApiPage<OrderReviewService.Summary>> list(
            @RequestParam(defaultValue = "OPEN") String state,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(reviews.list(state, page, size));
    }

    @GetMapping("/{id}")
    public ResponseEntity<OrderReviewService.Detail> detail(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reviews.detail(id));
    }

    @PostMapping("/{id}/decision")
    public ResponseEntity<OrderReviewService.Detail> decide(@PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String reviewVersion,
            @RequestBody OrderReviewService.Decision decision) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(reviews.decide(id, CommandHeaders.ifMatchVersion(reviewVersion), decision));
    }
}
