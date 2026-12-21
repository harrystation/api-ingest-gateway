package com.harrystation.ingest.ingest;

import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class IngestController {

    private final IngestService ingestService;

    public IngestController(IngestService ingestService) {
        this.ingestService = ingestService;
    }

    @PostMapping("/api/insert")
    public InsertResponse insert(
        @RequestHeader(value = "X-API-Key", required = false) String apiKey,
        @Valid @RequestBody InsertRequest request
    ) {
        return ingestService.insert(apiKey, request);
    }
}
