package com.rowad.tasks.files;

import com.rowad.operations.BusinessRuleException;
import com.rowad.operations.StorageCapacityService;
import com.rowad.identity.AuthorizationPolicy;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.util.WebUtils;

@RestController
@RequestMapping("/api/v1/uploads")
public class UploadController {
    private final TemporaryUploadService uploads;
    private final UploadPolicy policy;
    private final StorageCapacityService capacity;
    private final AuthorizationPolicy authorization;

    public UploadController(TemporaryUploadService uploads, UploadPolicy policy,
            StorageCapacityService capacity, AuthorizationPolicy authorization) {
        this.uploads = uploads;
        this.policy = policy;
        this.capacity = capacity;
        this.authorization = authorization;
    }

    @GetMapping("/capacity")
    public StorageCapacityService.UploadView capacity() {
        authorization.requireGrant(authorization.currentActor(), "tasks.create");
        return capacity.uploadView();
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<TemporaryUploadService.StagedUpload> create(
            @RequestPart("file") MultipartFile file, HttpServletRequest request) {
        MultipartHttpServletRequest multipart = WebUtils.getNativeRequest(request,
                MultipartHttpServletRequest.class);
        if (multipart == null) {
            throw BusinessRuleException.invalidInput("UPLOAD_MULTIPART_REQUIRED",
                    "يجب إرسال الملف بصيغة رفع صحيحة.");
        }
        policy.requireSingleFile(multipart.getMultiFileMap().values().stream()
                .mapToInt(java.util.List::size).sum());
        if (multipart.getParameterMap().size() != 0) {
            throw BusinessRuleException.invalidInput("UPLOAD_FIELDS",
                    "يجب إرسال ملف واحد دون حقول إضافية.");
        }
        return ResponseEntity.status(201).body(uploads.stage(file));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        uploads.cancel(id);
        return ResponseEntity.noContent().build();
    }
}
