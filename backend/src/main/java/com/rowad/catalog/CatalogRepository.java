package com.rowad.catalog;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Parameterized catalog persistence; order history keeps its own snapshots. */
@Repository
public class CatalogRepository {
    private static final String COLUMNS = "i.id,i.name_ar,i.category_id,c.code,c.name_ar,"
            + "i.kind,i.unit,i.gross_price,i.active,i.version,i.created_at,i.updated_at,"
            + "i.source_code,i.description_ar,i.material_ar,i.delivery_hours,i.warranty_ar,"
            + "COALESCE(iu.use_count,0),COALESCE(cu.use_count,0)";
    private static final String USAGE_JOINS = " LEFT JOIN catalog_item_usage iu ON iu.catalog_item_id=i.id"
            + " LEFT JOIN catalog_category_usage cu ON cu.category_id=c.id ";
    private final JdbcTemplate jdbc;

    public CatalogRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record Item(UUID id, String nameAr, UUID categoryId, String categoryCode,
            String categoryNameAr, CatalogKind kind, String unit, BigDecimal grossPrice,
            boolean active, long version, Instant createdAt, Instant updatedAt,
            String sourceCode, String descriptionAr, String materialAr,
            Integer deliveryHours, String warrantyAr, long usageCount,
            long categoryUsageCount) {}

    public record Option(UUID id, String labelAr, String priceRule,
            BigDecimal priceValue, String groupKey) {}

    public List<Option> options(UUID itemId) {
        return jdbc.query("SELECT id,label_ar,price_rule,price_value,group_key "
                + "FROM catalog_option WHERE catalog_item_id=? ORDER BY position",
                (row, index) -> new Option(row.getObject(1, UUID.class), row.getString(2),
                        row.getString(3), row.getBigDecimal(4), row.getString(5)), itemId);
    }

    public record Category(UUID id, String code, String nameAr, boolean active) {}

    public List<Item> selectable(String search, int size, long offset) {
        return jdbc.query("SELECT " + COLUMNS + " FROM catalog_item i "
                + "JOIN catalog_category c ON c.id=i.category_id "
                + USAGE_JOINS
                + "WHERE i.active=true AND c.active=true AND i.gross_price>0 "
                + "AND (?='' OR position(lower(?) in lower(i.name_ar))>0) "
                + "ORDER BY i.name_ar,i.id LIMIT ? OFFSET ?", this::item,
                search, search, size, offset);
    }

    public long selectableCount(String search) {
        Long result = jdbc.queryForObject("SELECT count(*) FROM catalog_item i "
                + "JOIN catalog_category c ON c.id=i.category_id "
                + "WHERE i.active=true AND c.active=true AND i.gross_price>0 "
                + "AND (?='' OR position(lower(?) in lower(i.name_ar))>0)",
                Long.class, search, search);
        return result == null ? 0 : result;
    }

    public List<Item> all(String search, int size, long offset) {
        return jdbc.query("SELECT " + COLUMNS + " FROM catalog_item i "
                + "JOIN catalog_category c ON c.id=i.category_id "
                + USAGE_JOINS
                + "WHERE (?='' OR position(lower(?) in lower(i.name_ar))>0) "
                + "ORDER BY i.created_at DESC,i.id DESC LIMIT ? OFFSET ?", this::item,
                search, search, size, offset);
    }

    public long allCount(String search) {
        Long result = jdbc.queryForObject("SELECT count(*) FROM catalog_item i "
                + "WHERE ?='' OR position(lower(?) in lower(i.name_ar))>0",
                Long.class, search, search);
        return result == null ? 0 : result;
    }

    public Item find(UUID id, boolean lock) {
        List<Item> rows = jdbc.query("SELECT " + COLUMNS + " FROM catalog_item i "
                + "JOIN catalog_category c ON c.id=i.category_id " + USAGE_JOINS + "WHERE i.id=?"
                + (lock ? " FOR UPDATE OF i" : ""), this::item, id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** Shares locks with category edits and item edits until the order transaction ends. */
    public Item lockSelectableForSnapshot(UUID id) {
        List<Item> rows = jdbc.query("SELECT " + COLUMNS + " FROM catalog_item i "
                + "JOIN catalog_category c ON c.id=i.category_id "
                + USAGE_JOINS
                + "WHERE i.id=? AND i.active=true AND c.active=true AND i.gross_price>0 "
                + "FOR SHARE OF i,c", this::item, id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public Category category(UUID id) {
        List<Category> rows = jdbc.query("SELECT id,code,name_ar,active FROM catalog_category "
                + "WHERE id=?", (row, index) -> new Category(row.getObject(1, UUID.class),
                row.getString(2), row.getString(3), row.getBoolean(4)), id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public List<Category> activeCategories() {
        return jdbc.query("SELECT id,code,name_ar,active FROM catalog_category "
                + "WHERE active=true ORDER BY name_ar,id",
                (row, index) -> new Category(row.getObject(1, UUID.class),
                        row.getString(2), row.getString(3), row.getBoolean(4)));
    }

    public List<Item> inactive(String search, int size, long offset) {
        return jdbc.query("SELECT " + COLUMNS + " FROM catalog_item i "
                + "JOIN catalog_category c ON c.id=i.category_id "
                + USAGE_JOINS
                + "WHERE i.active=false AND (?='' OR position(lower(?) in lower(i.name_ar))>0) "
                + "ORDER BY i.created_at DESC,i.id DESC LIMIT ? OFFSET ?", this::item,
                search, search, size, offset);
    }

    public long inactiveCount(String search) {
        Long result = jdbc.queryForObject("SELECT count(*) FROM catalog_item i "
                + "WHERE i.active=false AND (?='' OR position(lower(?) in lower(i.name_ar))>0)",
                Long.class, search, search);
        return result == null ? 0 : result;
    }

    public void insert(UUID id, String name, UUID categoryId, CatalogKind kind,
            String unit, BigDecimal price, boolean active) {
        jdbc.update("INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) "
                + "VALUES (?,?,?,?,?,?,?)", id, name, categoryId, kind.name(), unit, price, active);
    }

    public int update(UUID id, long version, String name, UUID categoryId, CatalogKind kind,
            String unit, BigDecimal price, boolean active) {
        return jdbc.update("UPDATE catalog_item SET name_ar=?,category_id=?,kind=?,unit=?,"
                + "gross_price=?,active=?,updated_at=clock_timestamp(),version=version+1 "
                + "WHERE id=? AND version=?", name, categoryId, kind.name(), unit, price,
                active, id, version);
    }

    public int retire(UUID id, long version) {
        return jdbc.update("UPDATE catalog_item SET active=false,updated_at=clock_timestamp(),"
                + "version=version+1 WHERE id=? AND version=?", id, version);
    }

    public boolean referenced(UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM order_line WHERE catalog_item_id=?)",
                Boolean.class, id));
    }

    public boolean seedItem(UUID id) {
        return id.toString().matches("00000000-0000-4000-8400-0000000000(0[1-9]|[12][0-9]|30)");
    }

    public int delete(UUID id, long version) {
        return jdbc.update("DELETE FROM catalog_item WHERE id=? AND version=?", id, version);
    }

    private Item item(ResultSet row, int index) throws SQLException {
        return new Item(row.getObject(1, UUID.class), row.getString(2),
                row.getObject(3, UUID.class), row.getString(4), row.getString(5),
                CatalogKind.valueOf(row.getString(6)), row.getString(7),
                row.getBigDecimal(8), row.getBoolean(9), row.getLong(10),
                row.getTimestamp(11).toInstant(), row.getTimestamp(12).toInstant(),
                row.getString(13), row.getString(14), row.getString(15),
                row.getObject(16, Integer.class), row.getString(17),
                row.getLong(18), row.getLong(19));
    }
}
