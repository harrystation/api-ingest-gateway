package com.harrystation.ingest.grant;

import com.harrystation.ingest.common.PageResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin")
public class DataSourceGrantController {

    private final DataSourceGrantService service;

    public DataSourceGrantController(DataSourceGrantService service) {
        this.service = service;
    }

    @GetMapping("/users/{userId}/data-source-grants")
    public PageResponse<DataSourceGrantResponse> list(
        @PathVariable long userId,
        @RequestParam(required = false) String status,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize,
        @RequestParam(required = false) String sort,
        @RequestParam(required = false) String direction
    ) {
        return service.page(userId, status, page, pageSize, sort, direction);
    }

    @PostMapping("/users/{userId}/data-source-grants")
    public DataSourceGrantResponse create(
        @PathVariable long userId,
        @RequestBody DataSourceGrantCreateRequest request
    ) {
        return service.create(userId, request);
    }

    @GetMapping("/data-source-grants/{grantId}")
    public DataSourceGrantResponse get(@PathVariable long grantId) {
        return service.get(grantId);
    }

    @PutMapping("/data-source-grants/{grantId}")
    public DataSourceGrantResponse update(
        @PathVariable long grantId,
        @RequestBody DataSourceGrantUpdateRequest request
    ) {
        return service.update(grantId, request);
    }

    @PostMapping("/data-source-grants/{grantId}/revoke")
    public DataSourceGrantResponse revoke(
        @PathVariable long grantId,
        @RequestBody DataSourceGrantRevokeRequest request
    ) {
        return service.revoke(grantId, request);
    }
}
