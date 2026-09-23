package com.rowad.orders;

import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/orders")
public class OrderPreviewController {
    private final OrderDraftResolver drafts;

    public OrderPreviewController(OrderDraftResolver drafts) { this.drafts = drafts; }

    @PostMapping("/preview")
    public ResponseEntity<OrderDraftResolver.PreviewResponse> preview(
            @Valid @RequestBody OrderPreviewRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(drafts.preview(request));
    }
}
