package com.rowad.catalog;

import com.rowad.shared.api.ApiPage;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/catalog")
public class CatalogController {
    private final CatalogService catalog;

    public CatalogController(CatalogService catalog) { this.catalog = catalog; }

    @GetMapping("/items")
    public ResponseEntity<ApiPage<CatalogService.ItemView>> list(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "false") boolean includeInactive,
            @RequestParam(required = false) String status) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(status == null ? catalog.list(page, size, search, includeInactive)
                        : catalog.list(page, size, search, status));
    }

    @GetMapping("/categories")
    public ResponseEntity<java.util.List<CatalogService.CategoryView>> categories() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(catalog.categories());
    }
}
