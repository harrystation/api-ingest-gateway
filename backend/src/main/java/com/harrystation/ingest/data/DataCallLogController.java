package com.harrystation.ingest.data;

import com.harrystation.ingest.common.PageResponse;
import java.time.Instant;
import org.springframework.format.annotation.DateTimeFormat;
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
    public PageResponse<DataCallLogView> list(
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize,
        @RequestParam(required = false) String sort,
        @RequestParam(required = false) String direction,
        @RequestParam(required = false)
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
        @RequestParam(required = false)
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
        @RequestParam(required = false) Long dataSourceId,
        @RequestParam(required = false) String operation,
        @RequestParam(required = false) String status,
        @RequestParam(required = false) String requestId,
        @RequestParam(required = false) String traceId,
        @RequestParam(required = false) Long tokenId
    ) {
        return repository.page(
            page,
            pageSize,
            sort,
            direction,
            from,
            to,
            dataSourceId,
            operation,
            status,
            requestId,
            traceId,
            tokenId);
    }
}
