package com.harrystation.ingest.token;

import com.harrystation.ingest.auth.AdminAuthInterceptor;
import com.harrystation.ingest.auth.AuthUser;
import com.harrystation.ingest.common.PageResponse;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/me/tokens")
public class UserTokenController {

    private final UserTokenService service;

    public UserTokenController(UserTokenService service) {
        this.service = service;
    }

    @GetMapping("/page")
    public PageResponse<ApiTokenResponse> page(
        @RequestAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) AuthUser user,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize,
        @RequestParam(required = false) String sort,
        @RequestParam(required = false) String direction,
        @RequestParam(defaultValue = "active") String status,
        @RequestParam(required = false) String name,
        @RequestParam(required = false) Long dataSourceId
    ) {
        return service.pageForUser(
            user.id(), page, pageSize, sort, direction, name, dataSourceId, status);
    }

    @GetMapping("/{id}")
    public ApiTokenResponse get(
        @RequestAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) AuthUser user,
        @PathVariable long id
    ) {
        return service.getForUser(user.id(), id);
    }

    @PostMapping
    public ApiTokenSecretResponse create(
        @RequestAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) AuthUser user,
        @RequestBody UserTokenCreateRequest request
    ) {
        return service.createForUser(user.id(), request);
    }

    @PutMapping("/{id}")
    public ApiTokenResponse update(
        @RequestAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) AuthUser user,
        @PathVariable long id,
        @RequestBody UserTokenUpdateRequest request
    ) {
        return service.updateForUser(user.id(), id, request);
    }

    @PostMapping("/{id}/rotate")
    public ApiTokenSecretResponse rotate(
        @RequestAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) AuthUser user,
        @PathVariable long id
    ) {
        return service.rotateForUser(user.id(), id);
    }

    @PostMapping("/{id}/revoke")
    public Map<String, Object> revoke(
        @RequestAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) AuthUser user,
        @PathVariable long id
    ) {
        service.revokeForUser(user.id(), id);
        return Map.of("message", "Token 已撤销");
    }

    public record DeleteRequest(List<Long> ids) {
    }

    @PostMapping("/delete")
    public Map<String, Object> deleteMany(
        @RequestAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) AuthUser user,
        @RequestBody DeleteRequest request
    ) {
        service.archiveForUser(user.id(), request == null ? null : request.ids());
        return Map.of("message", "Token已从列表移除，历史记录保留");
    }

    @PostMapping("/{id}/delete")
    public Map<String, Object> deleteOne(
        @RequestAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) AuthUser user,
        @PathVariable long id
    ) {
        service.archiveForUser(user.id(), List.of(id));
        return Map.of("message", "Token已从列表移除，历史记录保留");
    }
}
