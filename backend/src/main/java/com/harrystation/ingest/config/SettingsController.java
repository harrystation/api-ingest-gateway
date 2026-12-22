package com.harrystation.ingest.config;

import com.harrystation.ingest.auth.AdminAuthInterceptor;
import com.harrystation.ingest.auth.AuthUser;
import java.util.ArrayList;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/settings")
public class SettingsController {

    public record SettingChange(String key, String value, Long version) {
    }

    public record SettingsUpdateRequest(Long version, List<SettingChange> changes) {
    }

    private final AdminSettingsService settingsService;

    public SettingsController(AdminSettingsService settingsService) {
        this.settingsService = settingsService;
    }

    @GetMapping
    public AdminSettingsService.SettingsSnapshot list() {
        return settingsService.list();
    }

    @PutMapping
    public AdminSettingsService.SettingsSnapshot update(
        @RequestBody SettingsUpdateRequest request,
        @RequestAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) AuthUser actor
    ) {
        if (request == null || request.version() == null) {
            throw new com.harrystation.ingest.common.ApiException(
                org.springframework.http.HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "缺少设置版本");
        }
        List<AdminSettingsService.Change> changes = new ArrayList<>();
        if (request.changes() != null) {
            for (SettingChange change : request.changes()) {
                if (change != null) {
                    changes.add(new AdminSettingsService.Change(
                        change.key(),
                        change.value(),
                        change.version()));
                }
            }
        }
        return settingsService.update(changes, actor.username(), request.version());
    }
}
