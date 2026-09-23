package com.rowad.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "company_settings")
public class CompanySettings {
    @Id private Short id;
    @Column(name = "legal_name", nullable = false, length = 200) private String legalName;
    @Column(name = "commercial_registration", nullable = false, length = 30) private String commercialRegistration;
    @Column(name = "vat_registration", nullable = false, length = 30) private String vatRegistration;
    @Column(nullable = false, length = 500) private String address;
    @Column(length = 50) private String phone;
    @Column(length = 254) private String email;
    @Column(length = 255) private String website;
    @Column(name = "active_logo_asset_id") private UUID activeLogoAssetId;
    @Column(name = "active_logo_version") private Integer activeLogoVersion;
    @Version @Column(nullable = false) private long version;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;

    protected CompanySettings() {}

    public Short getId() { return id; }
    public String getLegalName() { return legalName; }
    public String getAddress() { return address; }
    public UUID getActiveLogoAssetId() { return activeLogoAssetId; }
}
