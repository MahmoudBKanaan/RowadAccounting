package com.rowad.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "brand_asset")
public class BrandAsset {
    @Id private UUID id;
    @Column(name = "asset_code", nullable = false, length = 64) private String assetCode;
    @Column(name = "asset_version", nullable = false) private int assetVersion;
    @Column(nullable = false, length = 255) private String filename;
    @Column(name = "media_type", nullable = false, length = 100) private String mediaType;
    @Column(name = "checksum_sha256", nullable = false, length = 64) private String checksumSha256;
    @Column(name = "image_data", nullable = false, columnDefinition = "bytea") private byte[] imageData;
    @Column(name = "approved_at", nullable = false) private Instant approvedAt;
    @Column(name = "created_at", nullable = false) private Instant createdAt;

    protected BrandAsset() {}

    public UUID getId() { return id; }
    public int getAssetVersion() { return assetVersion; }
    public String getChecksumSha256() { return checksumSha256; }
}
