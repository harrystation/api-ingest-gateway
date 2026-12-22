package com.harrystation.ingest.datasource;

import com.harrystation.ingest.common.PageResponse;
import com.harrystation.ingest.metadata.ColumnListResponse;
import com.harrystation.ingest.metadata.TableListResponse;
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
import org.springframework.web.bind.annotation.RequestParam;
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

    @GetMapping("/page")
    public PageResponse<DataSourceResponse> page(
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize,
        @RequestParam(required = false) String sort,
        @RequestParam(required = false) String direction,
        @RequestParam(required = false) String name,
        @RequestParam(required = false) Long driverId,
        @RequestParam(required = false) Boolean enabled
    ) {
        return service.page(page, pageSize, sort, direction, name, driverId, enabled);
    }

    @GetMapping("/{id}")
    public DataSourceResponse get(@PathVariable long id) {
        return service.get(id);
    }

    @PostMapping
    public DataSourceResponse create(@Valid @RequestBody DataSourceRequest request) {
        return service.create(request);
    }

    @PutMapping("/{id}")
    public DataSourceResponse update(
        @PathVariable long id,
        @Valid @RequestBody DataSourceRequest request
    ) {
        return service.update(id, request);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable long id) {
        service.delete(id);
        return Map.of("message", "已删除");
    }

    @PostMapping("/test")
    public ConnectionTestResponse test(@RequestBody TestConnectionRequest request) {
        return service.testUnsaved(request);
    }

    @PostMapping("/{id}/test")
    public ConnectionTestResponse testSaved(@PathVariable long id) {
        return service.testSaved(id);
    }

    @GetMapping("/{id}/tables")
    public TableListResponse tables(
        @PathVariable long id,
        @RequestParam(required = false) String catalog,
        @RequestParam(required = false) String schema
    ) {
        return service.listTables(id, catalog, schema);
    }

    @GetMapping("/{id}/columns")
    public ColumnListResponse columns(
        @PathVariable long id,
        @RequestParam(required = false) String catalog,
        @RequestParam(required = false) String schema,
        @RequestParam String table
    ) {
        return service.listColumns(id, catalog, schema, table);
    }
}
