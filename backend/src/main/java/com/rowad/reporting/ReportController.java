package com.rowad.reporting;

import com.rowad.shared.validation.ApiInputException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Authorized report entry point with fixed family dispatch. */
@RestController
@RequestMapping("/api/v1/reports")
public final class ReportController {
    private final ReportAuthorization authorization;
    private final ReportRegistry registry;
    private final ReportQueryDispatcher dispatcher;

    public ReportController(ReportAuthorization authorization, ReportRegistry registry,
            ReportQueryDispatcher dispatcher) {
        this.authorization = authorization;
        this.registry = registry;
        this.dispatcher = dispatcher;
    }

    @GetMapping("/{type}")
    public ResponseEntity<ReportResult> get(@PathVariable String type,
            @RequestParam MultiValueMap<String, String> raw) {
        authorization.requireRead();
        ReportRegistry.Definition definition = registry.require(type);
        Map<String, String> single = new LinkedHashMap<>();
        raw.forEach((key, values) -> {
            if (values.size() != 1) throw ApiInputException.malformed(
                    "DUPLICATE_REPORT_FILTER", "لا تكرر معلمة التقرير نفسها.");
            single.put(key, values.getFirst());
        });
        ReportFilter filter = ReportFilter.parse(definition, single);
        ReportResult result = dispatcher.read(definition, filter);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
}
