package com.rowad.shared.api;

import com.rowad.shared.validation.CodePointLength;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;

/** Attachment verification and at-least-one-DESIGN rule remain service/database checks. */
public record TaskCreateRequestDto(
        @NotBlank(message = "عنوان المهمة مطلوب.") @CodePointLength(max = 200,
                message = "عنوان المهمة طويل جداً.") String title,
        @CodePointLength(max = 5000, message = "وصف المهمة طويل جداً.") String description,
        @CodePointLength(max = 2000, message = "شروط المهمة طويلة جداً.") String conditions,
        List<String> applicationOptions,
        @NotEmpty(message = "أرفق ملف تصميم واحداً على الأقل.")
        @Size(max = 10, message = "عدد المرفقات يتجاوز الحد المسموح.")
        List<@Valid TaskAttachmentRequestDto> attachments) {
}
