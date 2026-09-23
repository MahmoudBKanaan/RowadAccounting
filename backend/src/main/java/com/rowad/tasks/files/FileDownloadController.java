package com.rowad.tasks.files;

import com.rowad.identity.ScopedReadService;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/** Each request resolves the file through a currently readable parent task. */
@RestController
@RequestMapping("/api/v1/files")
public final class FileDownloadController {
    private final ScopedReadService reads;
    private final FileStore files;
    private final FilenamePolicy names;
    private final ThumbnailService thumbnails;

    public FileDownloadController(ScopedReadService reads, FileStore files,
            FilenamePolicy names, ThumbnailService thumbnails) {
        this.reads = reads;
        this.files = files;
        this.names = names;
        this.thumbnails = thumbnails;
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<StreamingResponseBody> download(@PathVariable UUID id) {
        FileStore.Blob blob = authorized(id);
        // Fail before committing response headers when an immutable blob is absent/changed.
        files.verifyFinal(blob);
        StreamingResponseBody body = output -> files.copyFinal(blob, output);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(blob.byteSize())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        names.requireSafe(blob.originalName()).attachmentDisposition())
                .header("X-Content-Type-Options", "nosniff")
                .header("Cross-Origin-Resource-Policy", "same-origin")
                .header("Referrer-Policy", "no-referrer")
                .body(body);
    }

    @GetMapping(value = "/{id}/thumbnail", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> thumbnail(@PathVariable UUID id) {
        byte[] png = thumbnails.render(authorized(id));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.IMAGE_PNG)
                .contentLength(png.length)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=thumbnail.png")
                .header("X-Content-Type-Options", "nosniff")
                .header("Cross-Origin-Resource-Policy", "same-origin")
                .header("Referrer-Policy", "no-referrer")
                .body(png);
    }

    private FileStore.Blob authorized(UUID fileId) {
        ScopedReadService.FileReference reference = reads.taskFile(fileId);
        return new FileStore.Blob(reference.storageKey(), reference.originalName(),
                reference.byteSize(), reference.mimeClassification(), reference.sha256());
    }
}
