package com.rowad.catalog;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class BrandAssetRepository {
    private final JdbcTemplate jdbc;

    public BrandAssetRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record Asset(UUID id, String code, int version, String filename,
            String checksum, byte[] imageData) {}

    public Asset find(UUID id) {
        List<Asset> rows = jdbc.query("SELECT id,asset_code,asset_version,filename,"
                + "checksum_sha256,image_data FROM brand_asset WHERE id=?", this::asset, id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public Asset findByChecksum(String code, String checksum) {
        List<Asset> rows = jdbc.query("SELECT id,asset_code,asset_version,filename,"
                + "checksum_sha256,image_data FROM brand_asset WHERE asset_code=? "
                + "AND checksum_sha256=? ORDER BY asset_version LIMIT 1", this::asset,
                code, checksum);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public int nextVersion(String code) {
        Long next = jdbc.queryForObject("SELECT coalesce(max(asset_version),0)::bigint+1 "
                + "FROM brand_asset WHERE asset_code=?", Long.class, code);
        if (next == null || next <= 0 || next > Integer.MAX_VALUE) {
            throw new IllegalStateException("Logo version exhausted");
        }
        return next.intValue();
    }

    public void insert(UUID id, String code, int version, String filename,
            String checksum, byte[] imageData) {
        jdbc.update("INSERT INTO brand_asset(id,asset_code,asset_version,filename,media_type,"
                + "checksum_sha256,image_data,approved_at) VALUES (?,?,?,?,'image/png',?,?,"
                + "clock_timestamp())", id, code, version, filename, checksum, imageData);
    }

    private Asset asset(ResultSet rs, int ignored) throws SQLException {
        return new Asset(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3),
                rs.getString(4), rs.getString(5), rs.getBytes(6));
    }
}
