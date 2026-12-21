package com.harrystation.ingest.log;

import java.util.List;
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
}
