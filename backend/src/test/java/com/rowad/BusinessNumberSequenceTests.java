package com.rowad;

import com.rowad.documents.InvoiceNumberService;
import com.rowad.documents.ReceiptNumberService;
import com.rowad.operations.BusinessNumberAllocator;
import com.rowad.operations.BusinessRuleException;
import com.rowad.orders.OrderNumber;
import com.rowad.orders.OrderNumberService;
import com.rowad.tasks.TaskNumberService;
import com.rowad.testing.DisposableDatabaseGuard;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ROWAD_DB_URL", matches = ".+")
class BusinessNumberSequenceTests {
    @DynamicPropertySource
    static void refuseNonDisposableDatabaseBeforeContextStarts(DynamicPropertyRegistry ignored) {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
    }

    @Autowired private OrderNumberService orders;
    @Autowired private ObjectMapper objectMapper;

    private Connection runtimeConnection() throws Exception {
        return DriverManager.getConnection(System.getenv("ROWAD_DB_URL"),
                System.getenv("ROWAD_DB_RUNTIME_USER"), System.getenv("ROWAD_DB_RUNTIME_PASSWORD"));
    }

    private static JdbcTemplate on(Connection connection) {
        return new JdbcTemplate(new SingleConnectionDataSource(connection, true));
    }

    @Test
    void firstFreshOrderSequenceValueIsZeroAndJsonIsAnEightDigitString() throws Exception {
        try (Connection connection = runtimeConnection()) {
            JdbcTemplate jdbc = on(connection);
            jdbc.execute("CREATE TEMP SEQUENCE order_number_seq AS bigint INCREMENT BY 1 "
                    + "MINVALUE 0 MAXVALUE 99999999 START WITH 0 NO CYCLE CACHE 1");
            OrderNumberService isolated = new OrderNumberService(new BusinessNumberAllocator(jdbc));
            long first = isolated.allocateForNewOrder();
            assertEquals(0L, first);
            OrderNumber saved = isolated.committedNumber(first);
            assertEquals("00000000", saved.display());
            assertEquals("\"00000000\"", objectMapper.writeValueAsString(saved));
            assertEquals("\"99999999\"", objectMapper.writeValueAsString(new OrderNumber(99_999_999)));
            assertThrows(IllegalArgumentException.class, () -> new OrderNumber(100_000_000));
        }
    }

    @Test
    void concurrentOrderAllocationsAreUnique() throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(12);
        try {
            List<Callable<Long>> requests = new ArrayList<>();
            for (int i = 0; i < 24; i++) {
                requests.add(orders::allocateForNewOrder);
            }
            List<Long> values = new ArrayList<>();
            for (var result : workers.invokeAll(requests)) {
                values.add(result.get());
            }
            assertEquals(24, new HashSet<>(values).size());
            assertTrue(values.stream().allMatch(value -> value >= 0 && value <= 99_999_999));
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void rollbackDoesNotReuseAnAllocatedNumber() throws Exception {
        try (Connection connection = runtimeConnection()) {
            JdbcTemplate jdbc = on(connection);
            jdbc.execute("CREATE TEMP SEQUENCE order_number_seq AS bigint INCREMENT BY 1 "
                    + "MINVALUE 0 MAXVALUE 99999999 START WITH 0 NO CYCLE CACHE 1");
            OrderNumberService isolated = new OrderNumberService(new BusinessNumberAllocator(jdbc));
            connection.setAutoCommit(false);
            long rolledBack = isolated.allocateForNewOrder();
            connection.rollback();
            long next = isolated.allocateForNewOrder();
            assertEquals(rolledBack + 1, next);
            connection.rollback();
        }
    }

    @Test
    void maximumDoesNotWrapAndExistingReadsStillWork() throws Exception {
        try (Connection connection = runtimeConnection()) {
            JdbcTemplate jdbc = on(connection);
            jdbc.execute("CREATE TEMP SEQUENCE order_number_seq AS bigint INCREMENT BY 1 "
                    + "MINVALUE 0 MAXVALUE 99999999 START WITH 99999999 NO CYCLE CACHE 1");
            OrderNumberService isolated = new OrderNumberService(new BusinessNumberAllocator(jdbc));
            assertEquals(99_999_999L, isolated.allocateForNewOrder());
            BusinessRuleException exhausted = assertThrows(BusinessRuleException.class,
                    isolated::allocateForNewOrder);
            assertEquals("ORDER_NUMBER_EXHAUSTED", exhausted.code());
            assertEquals(HttpStatus.CONFLICT, exhausted.status());
            assertTrue(exhausted.getMessage().contains("الطلبات"));
            assertTrue(jdbc.queryForObject("SELECT count(*) FROM sales_order", Long.class) >= 0);
        }
    }

    @Test
    void documentAndTaskNamespacesStartSeparatelyAtOne() throws Exception {
        try (Connection connection = runtimeConnection()) {
            JdbcTemplate jdbc = on(connection);
            for (String kind : List.of("invoice", "receipt", "task")) {
                jdbc.execute("CREATE TEMP SEQUENCE " + kind + "_number_seq AS bigint INCREMENT BY 1 "
                        + "MINVALUE 1 MAXVALUE 99999999 START WITH 1 NO CYCLE CACHE 1");
            }
            BusinessNumberAllocator allocator = new BusinessNumberAllocator(jdbc);
            assertEquals(1L, new InvoiceNumberService(allocator).allocateForNewInvoice());
            assertEquals(1L, new ReceiptNumberService(allocator).allocateForNewReceipt());
            assertEquals(1L, new TaskNumberService(allocator).allocateForNewTask());
        }
    }
}
