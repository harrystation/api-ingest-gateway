package com.harrystation.ingest.token;

import com.harrystation.ingest.common.PageResponse;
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
@RequestMapping("/api/admin/tokens")
public class ApiTokenController {

    private final ApiTokenService service;

    public ApiTokenController(ApiTokenService service) {
        this.service = service;
    }

    @GetMapping
    public List<ApiTokenResponse> list() {
        return service.list();
    }

    @GetMapping("/page")
    public PageResponse<ApiTokenResponse> page(
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize,
        @RequestParam(required = false) String sort,
        @RequestParam(required = false) String direction,
        @RequestParam(required = false) String name,
        @RequestParam(required = false) Long dataSourceId,
        @RequestParam(required = false) Boolean enabled,
        @RequestParam(required = false) Boolean revoked,
        @RequestParam(required = false) String status,
        @RequestParam(required = false) String ownerType,
        @RequestParam(required = false) Long ownerUserId
    ) {
        return service.page(
            page, pageSize, sort, direction, name, dataSourceId, enabled, revoked,
            status, ownerType, ownerUserId);
    }

    @GetMapping("/{id}")
    public ApiTokenResponse get(@PathVariable long id) {
        return service.get(id);
    }

    @PostMapping
    public ApiTokenSecretResponse create(@RequestBody ApiTokenRequest request) {
        return service.create(request);
    }

    @PutMapping("/{id}")
    public ApiTokenResponse update(@PathVariable long id, @RequestBody ApiTokenRequest request) {
        return service.update(id, request);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> revoke(@PathVariable long id) {
        service.revoke(id);
        return Map.of("message", "Token 已撤销");
    }

    public record DeleteRequest(List<Long> ids) {}

    @PostMapping("/delete")
    public Map<String, Object> deleteMany(@RequestBody DeleteRequest request) {
        service.archive(request == null ? null : request.ids());
        return Map.of("message", "Token已从列表移除，历史记录保留");
    }

    @PostMapping("/{id}/delete")
    public Map<String, Object> deleteOne(@PathVariable long id) {
        service.archive(List.of(id));
        return Map.of("message", "Token已从列表移除，历史记录保留");
    }

    @PostMapping("/{id}/rotate")
    public ApiTokenSecretResponse rotate(@PathVariable long id) {
        return service.rotate(id);
    }
}
