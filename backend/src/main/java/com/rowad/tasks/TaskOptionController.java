package com.rowad.tasks;

import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/tasks/options")
public class TaskOptionController {
    private final TaskOptionService options;

    public TaskOptionController(TaskOptionService options) {
        this.options = options;
    }

    @GetMapping
    public ResponseEntity<List<TaskOptionService.Option>> list() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(options.listActive());
    }
}
