package com.rowad.reporting;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.operations.BusinessRuleException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Checks the current session, grants and original requester on every read. */
@Service
public class ReportJobService {
    private final AuthorizationPolicy authorization;
    private final ReportJobRepository jobs;
    private final ReportArtifactStore artifacts;

    public ReportJobService(AuthorizationPolicy authorization, ReportJobRepository jobs,
            ReportArtifactStore artifacts) {
        this.authorization = authorization;
        this.jobs = jobs;
        this.artifacts = artifacts;
    }

    public record Status(UUID id, String reportType, String state, int progressPct, int attempts,
            String errorCode, Instant asOf, Instant createdAt, Instant completedAt,
            Instant expiresAt, int partCount, String downloadUrl) {}
    public record Download(Path file, String mediaType, long byteSize) {}

    private ReportJobRepository.View authorized(UUID id) {
        AuthorizationPolicy.Actor actor = authorization.currentActor();
        authorization.requireReportExport(actor);
        ReportJobRepository.View view = jobs.view(id, actor.id());
        if (view == null) throw BusinessRuleException.notFound("REPORT_JOB_NOT_FOUND",
                "لم يتم العثور على طلب التقرير.");
        return view;
    }

    public Status status(UUID id) {
        ReportJobRepository.View view = authorized(id);
        boolean ready = "READY".equals(view.state()) && view.expiresAt() != null
                && Instant.now().isBefore(view.expiresAt());
        return new Status(view.id(), view.reportType(), ready ? "READY"
                : "READY".equals(view.state()) ? "EXPIRED" : view.state(),
                view.progressPct(), view.attempts(), view.errorCode(), view.asOf(),
                view.createdAt(), view.completedAt(), view.expiresAt(), view.partCount(),
                ready ? "/api/v1/report-jobs/" + id + "/download" : null);
    }

    public Download download(UUID id) {
        ReportJobRepository.View view = authorized(id);
        if (!"READY".equals(view.state()) || view.expiresAt() == null
                || !Instant.now().isBefore(view.expiresAt()))
            throw BusinessRuleException.notFound("REPORT_FILE_NOT_FOUND",
                    "ملف التقرير غير متاح أو انتهت صلاحيته.");
        Path file = artifacts.readable(view.storageKey(), view.mediaType(), view.byteSize());
        return new Download(file, view.mediaType(), view.byteSize());
    }
}
