package com.rowad.operations;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Call at the start of every business-write transaction, before side effects. */
@Component
public class BusinessMutationInterceptor {
    private final JdbcTemplate jdbc;

    public BusinessMutationInterceptor(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional(propagation = Propagation.MANDATORY)
    public void admit() {
        // FOR SHARE is retained until the caller's transaction ends. The
        // maintenance UPDATE requires an exclusive row lock and thus drains
        // all previously admitted transactions before it can commit.
        String phase = jdbc.queryForObject("SELECT phase FROM maintenance_state "
                + "WHERE singleton_id = 1 FOR SHARE", String.class);
        if (!"IDLE".equals(phase)) {
            throw BusinessRuleException.unavailable("LOCAL_MAINTENANCE",
                    "النظام في وضع الصيانة مؤقتاً. حاول مرة أخرى بعد اكتمال النسخ الاحتياطي.");
        }
    }
}
