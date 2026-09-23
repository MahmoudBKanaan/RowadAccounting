package com.rowad.operations;

import java.sql.SQLException;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Allocates only from fixed, independently versioned business namespaces. */
@Component
public final class BusinessNumberAllocator {
    public enum Kind {
        ORDER("SELECT nextval('order_number_seq')", "ORDER_NUMBER_EXHAUSTED",
                "تعذر إنشاء طلب جديد: انتهت أرقام الطلبات المتاحة."),
        INVOICE("SELECT nextval('invoice_number_seq')", "INVOICE_NUMBER_EXHAUSTED",
                "تعذر إصدار فاتورة جديدة: انتهت أرقام الفواتير المتاحة."),
        RECEIPT("SELECT nextval('receipt_number_seq')", "RECEIPT_NUMBER_EXHAUSTED",
                "تعذر إصدار إيصال جديد: انتهت أرقام الإيصالات المتاحة."),
        TASK("SELECT nextval('task_number_seq')", "TASK_NUMBER_EXHAUSTED",
                "تعذر إنشاء مهمة جديدة: انتهت أرقام المهام المتاحة.");

        private final String query;
        private final String errorCode;
        private final String arabicError;

        Kind(String query, String errorCode, String arabicError) {
            this.query = query;
            this.errorCode = errorCode;
            this.arabicError = arabicError;
        }
    }

    private final JdbcTemplate jdbc;

    public BusinessNumberAllocator(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long allocate(Kind kind) {
        try {
            Long value = jdbc.queryForObject(kind.query, Long.class);
            if (value == null) {
                throw new IllegalStateException("Sequence returned no value");
            }
            return value;
        } catch (DataAccessException exception) {
            for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
                if (cause instanceof SQLException sql && "2200H".equals(sql.getSQLState())) {
                    throw BusinessRuleException.conflict(kind.errorCode, kind.arabicError);
                }
            }
            throw exception;
        }
    }
}
