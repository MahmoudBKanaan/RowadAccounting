package com.rowad.shared.api;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.UUID;

public record TaskAttachmentRequestDto(
        UUID uploadId,
        UUID retainedFileId,
        @NotNull(message = "نوع المرفق مطلوب.")
        @Pattern(regexp = "DESIGN|MOCKUP", message = "نوع المرفق غير صالح.") String kind,
        int position,
        UUID orderLineId) {
    public TaskAttachmentRequestDto(UUID uploadId, UUID retainedFileId, String kind, int position) {
        this(uploadId, retainedFileId, kind, position, null);
    }
    public TaskAttachmentRequestDto(UUID uploadId, String kind) {
        this(uploadId, null, kind, 1, null);
    }
}
