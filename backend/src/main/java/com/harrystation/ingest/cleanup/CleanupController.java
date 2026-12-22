package com.harrystation.ingest.cleanup;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/cleanup-runs")
public class CleanupController {

    private final RetentionCleanupService cleanupService;

    public CleanupController(RetentionCleanupService cleanupService) {
        this.cleanupService = cleanupService;
    }

    @GetMapping
    public List<CleanupRun> list(@RequestParam(defaultValue = "100") int limit) {
        return cleanupService.list(limit);
    }

    @PostMapping
    public List<CleanupRun> run() {
        return cleanupService.runAll();
    }
}
