package com.harrystation.ingest.data;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/data-call-logs")
public class DataCallLogController {

    private final DataCallLogRepository repository;

    public DataCallLogController(DataCallLogRepository repository) {
        this.repository = repository;
    }

    @GetMapping
    public List<DataCallLogView> list(
        @RequestParam(defaultValue = "100") int limit,
        @RequestParam(required = false) String requestId,
        @RequestParam(required = false) String traceId,
        @RequestParam(required = false) Long tokenId,
        @RequestParam(required = false) Long dataSourceId,
        @RequestParam(required = false) String operation,
        @RequestParam(required = false) String status
    ) {
        return repository.list(limit, requestId, traceId, tokenId, dataSourceId, operation, status);
    }
}
