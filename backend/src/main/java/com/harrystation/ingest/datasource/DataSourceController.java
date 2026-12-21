package com.harrystation.ingest.datasource;

import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/datasources")
public class DataSourceController {

    private final DataSourceService service;

    public DataSourceController(DataSourceService service) {
        this.service = service;
    }

    @GetMapping
    public List<DataSourceResponse> list() {
        return service.list();
    }

    @PostMapping
    public DataSourceResponse create(@Valid @RequestBody DataSourceRequest request) {
        return service.create(request);
    }

    @PutMapping("/{id}")
    public DataSourceResponse update(@PathVariable long id, @Valid @RequestBody DataSourceRequest request) {
        return service.update(id, request);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable long id) {
        service.delete(id);
        return Map.of("code", 0, "message", "已删除");
    }

    @PostMapping("/test")
    public Map<String, Object> test(@RequestBody TestConnectionRequest request) {
        return Map.of("code", 0, "message", service.testConnection(request));
    }

    @GetMapping("/{id}/tables")
    public Map<String, Object> tables(@PathVariable long id) {
        return Map.of("tables", service.listTables(id));
    }
}
