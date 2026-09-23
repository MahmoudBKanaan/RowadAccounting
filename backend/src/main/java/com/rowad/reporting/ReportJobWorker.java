package com.rowad.reporting;

import com.rowad.documents.render.LocalPdfRenderer;
import com.rowad.operations.LocalWorkRegistry;
import java.nio.file.Path;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Renders one saved dataset per claim; a restart reclaims expired leases. */
@Component
public class ReportJobWorker {
    private static final Logger LOG = LoggerFactory.getLogger(ReportJobWorker.class);
    private final ReportJobRepository jobs;
    private final ReportArtifactStore artifacts;
    private final ReportPdfWriter writer;
    private final LocalPdfRenderer renderer;
    private final LocalWorkRegistry localWork;
    private final String workerId = "report-" + UUID.randomUUID().toString().substring(0, 12);

    public ReportJobWorker(ReportJobRepository jobs, ReportArtifactStore artifacts,
            ReportPdfWriter writer, LocalPdfRenderer renderer, LocalWorkRegistry localWork) {
        this.jobs = jobs;
        this.artifacts = artifacts;
        this.writer = writer;
        this.renderer = renderer;
        this.localWork = localWork;
    }

    @Scheduled(fixedDelayString = "${rowad.reports.poll-ms:2000}")
    public void poll() {
        try { processOne(); }
        catch (RuntimeException failure) {
            LOG.warn("Report worker cycle failed: {}", failure.getClass().getSimpleName());
        }
    }

    public boolean processOne() {
        if (!renderer.isConfigured() || !artifacts.isConfigured()) return false;
        LocalWorkRegistry.Ticket ticket = localWork.tryEnter();
        if (ticket == null) return false;
        try (ticket) {
            ReportJobRepository.Claim claim = jobs.claimNext(workerId);
            if (claim == null) return false;
            UUID storageKey = claim.token();
            Path output = null;
            String mediaType = "application/pdf";
            try {
                output = artifacts.newDestination(storageKey);
                ReportPdfWriter.Result result = writer.write(claim.id(), output,
                        (done, total) -> {
                            if (!jobs.progress(claim, Math.min(99, done * 99 / total)))
                                throw new IllegalStateException("Report claim lost");
                        });
                mediaType = result.mediaType();
                output = artifacts.publish(result.file(), storageKey, mediaType);
                if (!jobs.complete(claim, storageKey, result))
                    throw new IllegalStateException("Report claim lost at completion");
            } catch (Exception failure) {
                try { jobs.fail(claim, "REPORT_RENDER_FAILED"); }
                finally {
                    artifacts.delete(storageKey, mediaType);
                    if (!"application/pdf".equals(mediaType))
                        artifacts.delete(storageKey, "application/pdf");
                }
                LOG.warn("Report render attempt failed: {}", failure.getClass().getSimpleName());
            }
            return true;
        }
    }
}
