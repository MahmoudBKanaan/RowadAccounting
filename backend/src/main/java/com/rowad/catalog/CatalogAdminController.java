package com.rowad.catalog;

import com.rowad.shared.validation.CommandHeaders;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Versioned catalog management routes guarded by catalog.manage in the service. */
@RestController
@RequestMapping("/api/v1/admin/catalog/items")
public class CatalogAdminController {
    private final CatalogService catalog;

    public CatalogAdminController(CatalogService catalog) { this.catalog = catalog; }

    @PostMapping
    public ResponseEntity<CatalogService.ItemView> create(@RequestBody CatalogItemRequest body) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(catalog.create(body.toInput()));
    }

    @PutMapping("/{id}")
    public ResponseEntity<CatalogService.ItemView> update(@PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestBody CatalogItemRequest body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(catalog.update(id, CommandHeaders.ifMatchVersion(version), body.toInput()));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> retireOrDelete(@PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String version) {
        catalog.retireOrDelete(id, CommandHeaders.ifMatchVersion(version));
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
