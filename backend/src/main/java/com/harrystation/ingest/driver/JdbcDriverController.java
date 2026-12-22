package com.harrystation.ingest.driver;

import com.harrystation.ingest.auth.AdminAuthInterceptor;
import com.harrystation.ingest.auth.AuthUser;
import com.harrystation.ingest.common.PageResponse;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/admin/jdbc-drivers")
public class JdbcDriverController {

    private final JdbcDriverService service;

    public JdbcDriverController(JdbcDriverService service) {
        this.service = service;
    }

    @GetMapping
    public List<DriverResponse> list() {
        return service.list();
    }

    @GetMapping("/page")
    public PageResponse<DriverResponse> page(
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize,
        @RequestParam(required = false) String sort,
        @RequestParam(required = false) String direction,
        @RequestParam(required = false) String code,
        @RequestParam(required = false) String name,
        @RequestParam(required = false) Boolean enabled
    ) {
        return service.page(page, pageSize, sort, direction, code, name, enabled);
    }

    @GetMapping("/{id}")
    public DriverResponse get(@PathVariable long id) {
        return service.get(id);
    }

    @PostMapping("/upload")
    public DriverResponse upload(
        @RequestPart("file") MultipartFile file,
        @RequestParam String code,
        @RequestParam String name,
        @RequestParam String driverClass,
        @RequestParam(required = false) String versionLabel,
        @RequestAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) AuthUser actor
    ) {
        return service.upload(file, code, name, driverClass, versionLabel, actor.id());
    }

    @PutMapping("/{id}")
    public DriverResponse update(
        @PathVariable long id,
        @Valid @RequestBody UpdateDriverRequest request
    ) {
        return service.update(id, request);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable long id) {
        service.delete(id);
        return Map.of("message", "已删除");
    }
}
