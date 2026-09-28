package com.rowad.complaints;

import com.rowad.shared.api.ApiPage;
import com.rowad.tasks.files.FileStore;
import com.rowad.tasks.files.FilenamePolicy;
import java.util.List;
import java.util.UUID;
import java.util.Arrays;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/api/v1/complaints")
public class ComplaintController {
    private final ComplaintService complaints;
    private final FileStore files;
    private final FilenamePolicy filenames;

    public ComplaintController(ComplaintService complaints, FileStore files,
            FilenamePolicy filenames) {
        this.complaints = complaints;
        this.files = files;
        this.filenames = filenames;
    }

    @GetMapping("/types")
    public ResponseEntity<List<ComplaintService.TypeView>> types() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Arrays.stream(ComplaintService.Type.values())
                        .map(type -> new ComplaintService.TypeView(type.name(), type.getLabelAr()))
                        .toList());
    }

    @PostMapping
    public ResponseEntity<ComplaintService.Created> create(
            @RequestBody ComplaintService.CreateRequest request) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(complaints.create(request));
    }

    @GetMapping
    public ResponseEntity<ApiPage<ComplaintService.Summary>> list(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "PENDING") String status,
            @RequestParam(required = false) String typeCode,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Boolean anonymous,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(complaints.list(page, size,
                        new ComplaintService.Filters(status, typeCode, search, anonymous, from, to)));
    }

    @GetMapping("/mine")
    public ResponseEntity<ApiPage<ComplaintService.Summary>> mine(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String status) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(complaints.mine(page, size,
                        new ComplaintService.Filters(status, null, null, null, null, null)));
    }

    @GetMapping("/{id}")
    public ResponseEntity<ComplaintService.Detail> detail(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(complaints.detail(id));
    }

    @PostMapping("/{id}/decision")
    public ResponseEntity<ComplaintService.Detail> decide(@PathVariable UUID id,
            @RequestBody ComplaintService.Decision decision) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(complaints.decide(id, decision));
    }

    @GetMapping("/{id}/files/{fileId}")
    public ResponseEntity<StreamingResponseBody> download(@PathVariable UUID id,
            @PathVariable UUID fileId) {
        FileStore.Blob blob = complaints.download(id, fileId);
        files.verifyFinal(blob);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(blob.byteSize())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        filenames.requireSafe(blob.originalName()).attachmentDisposition())
                .header("X-Content-Type-Options", "nosniff")
                .header("Cross-Origin-Resource-Policy", "same-origin")
                .header("Referrer-Policy", "no-referrer")
                .body(output -> files.copyFinal(blob, output));
    }
}
