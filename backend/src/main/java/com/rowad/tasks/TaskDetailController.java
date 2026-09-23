package com.rowad.tasks;

import com.rowad.shared.api.TaskAttachmentRequestDto;
import com.rowad.shared.api.TaskCreateRequestDto;
import com.rowad.shared.api.ApiPage;
import com.rowad.shared.validation.ApiInputException;
import com.rowad.shared.validation.TaskListQuery;
import com.rowad.shared.commands.CommandResult;
import com.rowad.shared.validation.CommandHeaders;
import com.rowad.tasks.files.TaskAttachmentService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.util.MultiValueMap;

@RestController
@RequestMapping("/api/v1/tasks")
public class TaskDetailController {
    private final TaskQueryService tasks;
    private final TaskDraftService drafts;
    private final TaskExecutionService execution;

    public TaskDetailController(TaskQueryService tasks, TaskDraftService drafts,
            TaskExecutionService execution) {
        this.tasks = tasks;
        this.drafts = drafts;
        this.execution = execution;
    }

    @GetMapping
    public ResponseEntity<ApiPage<TaskQueryService.Summary>> list(
            @RequestParam MultiValueMap<String, String> raw) {
        Map<String, String> single = new LinkedHashMap<>();
        raw.forEach((name, values) -> {
            if (values.size() != 1) throw ApiInputException.malformed("DUPLICATE_FILTER",
                    "لا تكرر معلمة البحث نفسها.");
            single.put(name, values.getFirst());
        });
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(tasks.list(TaskListQuery.parse(single)));
    }

    @GetMapping("/{id}")
    public ResponseEntity<TaskDetailService.Detail> detail(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(tasks.detail(id));
    }

    @PostMapping
    public ResponseEntity<String> create(@Valid @RequestBody TaskCreateRequestDto request,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        CommandResult result = drafts.create(draft(request), CommandHeaders.idempotencyKey(key));
        return ResponseEntity.status(result.statusCode()).header(HttpHeaders.LOCATION,
                result.location()).contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore()).body(result.bodyJson());
    }

    @PutMapping("/{id}")
    public ResponseEntity<TaskDraftService.Saved> update(@PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String version,
            @Valid @RequestBody TaskCreateRequestDto request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                drafts.update(id, CommandHeaders.ifMatchVersion(version), draft(request)));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id,
            @RequestHeader(value = "If-Match", required = false) String version) {
        drafts.delete(id, CommandHeaders.ifMatchVersion(version));
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/{id}/start")
    public ResponseEntity<String> start(@PathVariable UUID id,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) String body) {
        if (body != null && !body.isBlank()) throw ApiInputException.malformed(
                "TASK_START_BODY", "لا ترسل بيانات فني عند بدء المهمة.");
        CommandResult result = execution.start(id, CommandHeaders.idempotencyKey(key));
        return ResponseEntity.status(result.statusCode()).contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore()).body(result.bodyJson());
    }

    @PostMapping("/{id}/complete")
    public ResponseEntity<String> complete(@PathVariable UUID id,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) String body) {
        if (body != null && !body.isBlank()) throw ApiInputException.malformed(
                "TASK_COMPLETE_BODY", "لا ترسل بيانات إضافية عند إكمال المهمة.");
        CommandResult result = execution.complete(id, CommandHeaders.idempotencyKey(key));
        return ResponseEntity.status(result.statusCode()).contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore()).body(result.bodyJson());
    }

    @PostMapping("/{id}/fail")
    public ResponseEntity<String> fail(@PathVariable UUID id,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) Map<String, Object> body) {
        if (body == null || !body.containsKey("failureReason")) {
            throw ApiInputException.invalid("TASK_FAILURE_REASON_INVALID",
                    "اكتب سبباً واضحاً للفشل من حرف إلى ٢٠٠٠ حرف.");
        }
        if (body.size() != 1 || !(body.get("failureReason") instanceof String reason)) {
            throw ApiInputException.malformed("TASK_FAIL_BODY",
                    "أرسل سبب الفشل فقط دون بيانات إضافية.");
        }
        CommandResult result = execution.fail(id, CommandHeaders.idempotencyKey(key), reason);
        return ResponseEntity.status(result.statusCode()).contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore()).body(result.bodyJson());
    }

    private static TaskDraftService.Draft draft(TaskCreateRequestDto request) {
        List<TaskAttachmentService.Selection> selections = request.attachments().stream()
                .map(TaskDetailController::selection).toList();
        return new TaskDraftService.Draft(request.title(), request.description(),
                request.conditions(), request.applicationOptions() == null
                        ? List.of() : request.applicationOptions(), selections);
    }

    private static TaskAttachmentService.Selection selection(TaskAttachmentRequestDto file) {
        return new TaskAttachmentService.Selection(file.uploadId(), file.retainedFileId(),
                file.kind() == null ? null : AttachmentKind.valueOf(file.kind()), file.position());
    }
}
