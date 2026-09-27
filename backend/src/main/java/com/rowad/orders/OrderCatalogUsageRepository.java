package com.rowad.orders;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Records the catalog choices from a newly saved order in its creation transaction. */
@Repository
public class OrderCatalogUsageRepository {
    private final JdbcTemplate jdbc;

    public OrderCatalogUsageRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordCreatedOrder(UUID orderId) {
        jdbc.update("INSERT INTO catalog_item_usage(catalog_item_id,use_count) "
                + "SELECT catalog_item_id,count(*) FROM order_line WHERE order_id=? "
                + "GROUP BY catalog_item_id ORDER BY catalog_item_id "
                + "ON CONFLICT (catalog_item_id) DO UPDATE "
                + "SET use_count=catalog_item_usage.use_count+EXCLUDED.use_count", orderId);
        jdbc.update("INSERT INTO catalog_category_usage(category_id,use_count) "
                + "SELECT category_id,count(*) FROM order_line WHERE order_id=? "
                + "GROUP BY category_id ORDER BY category_id "
                + "ON CONFLICT (category_id) DO UPDATE "
                + "SET use_count=catalog_category_usage.use_count+EXCLUDED.use_count", orderId);
    }
}
