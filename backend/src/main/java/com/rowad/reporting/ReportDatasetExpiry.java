package com.rowad.reporting;

import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.operations.LocalWorkRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Removes transient export inputs after 24 hours, even when no renderer ran. */
@Component
public class ReportDatasetExpiry {
    private static final Logger LOG = LoggerFactory.getLogger(ReportDatasetExpiry.class);
    private final JdbcTemplate jdbc;
    private final BusinessMutationInterceptor mutation;
    private final TransactionTemplate transactions;
    private final ReportJobRepository jobs;
    private final ReportArtifactStore artifacts;
    private final LocalWorkRegistry localWork;

    public ReportDatasetExpiry(JdbcTemplate jdbc, BusinessMutationInterceptor mutation,
            PlatformTransactionManager manager, ReportJobRepository jobs,
            ReportArtifactStore artifacts, LocalWorkRegistry localWork) {
        this.jdbc = jdbc;
        this.mutation = mutation;
        this.transactions = new TransactionTemplate(manager);
        this.jobs = jobs;
        this.artifacts = artifacts;
        this.localWork = localWork;
    }

    @Scheduled(initialDelayString = "${rowad.reports.cleanup-ms:3600000}",
            fixedDelayString = "${rowad.reports.cleanup-ms:3600000}")
    public void scheduled() {
        try {
            LocalWorkRegistry.Ticket ticket = localWork.tryEnter();
            if (ticket == null) return;
            try (ticket) {
                discardExpired();
                for (ReportJobRepository.Expired expired : jobs.expireReady(100))
                    artifacts.delete(expired.storageKey(), expired.mediaType());
                if (localWork.activeCount() == 1) artifacts.cleanupOrphans(jobs, 100);
            }
        }
        catch (RuntimeException failure) {
            LOG.warn("Report dataset cleanup failed: {}", failure.getClass().getSimpleName());
        }
    }

    public int discardExpired() {
        return transactions.execute(ignored -> discardInsideTransaction());
    }

    private int discardInsideTransaction() {
        mutation.admit();
        jdbc.update("UPDATE report_job SET state='FAILED',next_attempt_at=NULL,"
                + "claim_token=NULL,lease_expires_at=NULL,worker_id=NULL,"
                + "completed_at=CURRENT_TIMESTAMP,updated_at=CURRENT_TIMESTAMP,"
                + "last_error_code='REPORT_DATASET_EXPIRED',version=version+1 "
                + "WHERE id IN (SELECT job_id FROM report_job_dataset "
                + "WHERE discard_after <= CURRENT_TIMESTAMP) "
                + "AND (state IN ('PENDING','RETRY') OR "
                + "(state='RUNNING' AND lease_expires_at <= CURRENT_TIMESTAMP))");
        return jdbc.update("DELETE FROM report_job_dataset d USING report_job j "
                + "WHERE d.job_id=j.id AND d.discard_after <= CURRENT_TIMESTAMP "
                + "AND j.state <> 'RUNNING'");
    }
}
