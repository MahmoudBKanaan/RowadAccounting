package com.rowad.catalog;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Singleton settings row; issue-time reads lock the row for a stable snapshot. */
@Repository
public class CompanySettingsRepository {
    private static final String COLUMNS = "id,legal_name,commercial_registration,vat_registration,"
            + "address,phone,email,website,active_logo_asset_id,active_logo_version,version,updated_at";
    private final JdbcTemplate jdbc;

    public CompanySettingsRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record Row(short id, String legalName, String commercialRegistration,
            String vatRegistration, String address, String phone, String email,
            String website, UUID logoAssetId, Integer logoVersion, long version,
            Instant updatedAt) {}

    public Row current(String lock) {
        if (!List.of("", " FOR UPDATE", " FOR SHARE").contains(lock)) {
            throw new IllegalArgumentException("Unsupported settings lock");
        }
        List<Row> rows = jdbc.query("SELECT " + COLUMNS + " FROM company_settings WHERE id=1" + lock,
                this::row);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public int update(long version, String legalName, String commercialRegistration,
            String vatRegistration, String address, String phone, String email, String website) {
        return jdbc.update("UPDATE company_settings SET legal_name=?,commercial_registration=?,"
                + "vat_registration=?,address=?,phone=?,email=?,website=?,version=version+1,"
                + "updated_at=clock_timestamp() WHERE id=1 AND version=?",
                legalName, commercialRegistration, vatRegistration, address, phone, email,
                website, version);
    }

    public int selectLogo(long version, UUID assetId, int assetVersion) {
        return jdbc.update("UPDATE company_settings SET active_logo_asset_id=?,"
                + "active_logo_version=?,version=version+1,updated_at=clock_timestamp() "
                + "WHERE id=1 AND version=?", assetId, assetVersion, version);
    }

    private Row row(ResultSet rs, int ignored) throws SQLException {
        UUID logoAssetId = rs.getObject(9, UUID.class);
        int logoVersion = rs.getInt(10);
        Integer activeLogoVersion = rs.wasNull() ? null : logoVersion;
        return new Row(rs.getShort(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                logoAssetId, activeLogoVersion,
                rs.getLong(11), rs.getTimestamp(12).toInstant());
    }
}
