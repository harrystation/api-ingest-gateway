package com.harrystation.ingest.log;

import com.harrystation.ingest.common.PageResponse;
import java.time.Instant;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/logs")
public class LogController {

    private final IngestLogRepository repository;

    public LogController(IngestLogRepository repository) {
        this.repository = repository;
    }

    @GetMapping
    public List<IngestLogResponse> list(@RequestParam(defaultValue = "100") int limit) {
        return repository.list(limit);
    }

    @GetMapping("/page")
    public PageResponse<IngestLogResponse> page(
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize,
        @RequestParam(required = false) String sort,
        @RequestParam(required = false) String direction,
        @RequestParam(required = false)
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
        @RequestParam(required = false)
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
        @RequestParam(required = false) Long apiKeyId,
        @RequestParam(required = false) Long dataSourceId,
        @RequestParam(required = false) String status,
        @RequestParam(required = false) String requestId
    ) {
        return repository.page(
            page,
            pageSize,
            sort,
            direction,
            from,
            to,
            apiKeyId,
            dataSourceId,
            status,
            requestId);
    }
}
