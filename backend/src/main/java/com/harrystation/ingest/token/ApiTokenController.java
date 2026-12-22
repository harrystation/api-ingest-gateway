package com.harrystation.ingest.token;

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

    @PostMapping("/{id}/rotate")
    public ApiTokenSecretResponse rotate(@PathVariable long id) {
        return service.rotate(id);
    }
}
