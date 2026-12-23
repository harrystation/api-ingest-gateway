package com.harrystation.ingest.grant;

import com.harrystation.ingest.auth.AdminAuthInterceptor;
import com.harrystation.ingest.auth.AuthUser;
import com.harrystation.ingest.metadata.ColumnListResponse;
import com.harrystation.ingest.metadata.TableListResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/me/data-sources")
public class UserDataSourceController {

    private final UserDataSourceService service;

    public UserDataSourceController(UserDataSourceService service) {
        this.service = service;
    }

    @GetMapping
    public UserDataSourceListResponse list(
        @RequestAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) AuthUser user
    ) {
        return new UserDataSourceListResponse(service.listForUser(user.id()));
    }

    @GetMapping("/{dataSourceId}/tables")
    public TableListResponse tables(
        @RequestAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) AuthUser user,
        @PathVariable long dataSourceId,
        @RequestParam(required = false) String catalog,
        @RequestParam(required = false) String schema
    ) {
        return service.tables(user.id(), dataSourceId, catalog, schema);
    }

    @GetMapping("/{dataSourceId}/columns")
    public ColumnListResponse columns(
        @RequestAttribute(AdminAuthInterceptor.CURRENT_USER_ATTRIBUTE) AuthUser user,
        @PathVariable long dataSourceId,
        @RequestParam(required = false) String catalog,
        @RequestParam(required = false) String schema,
        @RequestParam String table
    ) {
        return service.columns(user.id(), dataSourceId, catalog, schema, table);
    }
}
