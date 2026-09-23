package com.rowad.reporting;

import java.util.Map;
import java.util.UUID;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import com.rowad.shared.commands.CommandResult;

/** Creates a durable export input; rendering and download are separate jobs. */
@RestController
@RequestMapping("/api/v1/report-jobs")
public final class ReportJobController {
    private final ReportExportService exports;
    private final ReportJobService jobs;

    public ReportJobController(ReportExportService exports, ReportJobService jobs) {
        this.exports = exports;
        this.jobs = jobs;
    }

    public record Request(String type, Map<String, Object> filters) {}

    @PostMapping
    public ResponseEntity<String> create(@RequestBody Request request,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        CommandResult result = exports.create(request.type(), request.filters(), key);
        return ResponseEntity.status(result.statusCode())
                .header(HttpHeaders.LOCATION, result.location())
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore()).body(result.bodyJson());
    }

    @GetMapping("/{id}")
    public ResponseEntity<ReportJobService.Status> status(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(jobs.status(id));
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<FileSystemResource> download(@PathVariable UUID id) {
        ReportJobService.Download download = jobs.download(id);
        String extension = "application/zip".equals(download.mediaType()) ? "zip" : "pdf";
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=report-" + id + "." + extension)
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(download.mediaType()))
                .contentLength(download.byteSize())
                .body(new FileSystemResource(download.file()));
    }
}
