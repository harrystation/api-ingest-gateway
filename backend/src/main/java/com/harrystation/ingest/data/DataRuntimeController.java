package com.harrystation.ingest.data;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping({"/api/admin/runtime", "/api/admin/data-runtime"})
public class DataRuntimeController {

    private final DataRuntimeService runtimeService;

    public DataRuntimeController(DataRuntimeService runtimeService) {
        this.runtimeService = runtimeService;
    }

    @GetMapping
    public Map<String, Object> snapshot() {
        return runtimeService.snapshot();
    }
}
