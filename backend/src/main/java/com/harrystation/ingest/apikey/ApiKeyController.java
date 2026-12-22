package com.harrystation.ingest.apikey;

import com.harrystation.ingest.common.PageResponse;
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
@RequestMapping("/api/admin/api-keys")
public class ApiKeyController {

    private final ApiKeyService service;

    public ApiKeyController(ApiKeyService service) {
        this.service = service;
    }

    @GetMapping
    public List<ApiKeyResponse> list() {
        return service.list();
    }

    @GetMapping("/page")
    public PageResponse<ApiKeyResponse> page(
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize,
        @RequestParam(required = false) String sort,
        @RequestParam(required = false) String direction,
        @RequestParam(required = false) String name,
        @RequestParam(required = false) Long dataSourceId,
        @RequestParam(required = false) Boolean enabled
    ) {
        return service.page(page, pageSize, sort, direction, name, dataSourceId, enabled);
    }

    @PostMapping
    public ApiKeyResponse create(@Valid @RequestBody ApiKeyCreateRequest request) {
        return service.create(request);
    }

    @PutMapping("/{id}")
    public ApiKeyResponse update(@PathVariable long id, @Valid @RequestBody ApiKeyUpdateRequest request) {
        return service.update(id, request);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable long id) {
        service.delete(id);
        return Map.of("code", 0, "message", "已删除");
    }
}
