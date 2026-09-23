package com.rowad.catalog;

import com.rowad.shared.validation.CommandHeaders;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Raw bounded PNG body avoids multipart pre-parsing of untrusted large files. */
@RestController
@RequestMapping("/api/v1/admin/brand-assets")
public class BrandAssetAdminController {
    private final BrandAssetService brands;

    public BrandAssetAdminController(BrandAssetService brands) { this.brands = brands; }

    @PostMapping(consumes = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<BrandAssetService.AssetView> upload(
            @RequestParam String variant, @RequestParam String filename,
            @RequestHeader(value = "If-Match", required = false) String version,
            HttpServletRequest request) throws IOException {
        BrandAssetService.UploadResult result = brands.uploadAndActivate(variant, filename,
                request.getInputStream(), CommandHeaders.ifMatchVersion(version));
        return ResponseEntity.status(result.created() ? 201 : 200)
                .cacheControl(CacheControl.noStore()).body(result.asset());
    }

    @GetMapping(value = "/{id}", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> active(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.IMAGE_PNG)
                .header("X-Content-Type-Options", "nosniff")
                .header("Cross-Origin-Resource-Policy", "same-origin")
                .header("Content-Security-Policy", "default-src 'none'; sandbox")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"rowad-logo.png\"")
                .body(brands.activeImage(id));
    }
}
