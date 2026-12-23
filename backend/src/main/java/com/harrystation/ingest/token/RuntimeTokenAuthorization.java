package com.harrystation.ingest.token;

import com.harrystation.ingest.auth.UserRecord;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.grant.DataSourceGrantRecord;
import java.util.List;

/**
 * Immutable, per-request runtime authorization snapshot. It is deliberately
 * separate from ApiTokenResponseMapper's display-only effective fields.
 */
public record RuntimeTokenAuthorization(
    AuthenticatedApiToken token,
    DataSourceRecord dataSource,
    UserRecord owner,
    DataSourceGrantRecord grant,
    List<TableIdentity> tokenAllowedTables,
    List<TableIdentity> grantAllowedTables,
    List<DataOperation> effectiveOperations,
    boolean effectiveAllowTableInfo
) {
    public RuntimeTokenAuthorization {
        tokenAllowedTables = List.copyOf(tokenAllowedTables);
        grantAllowedTables = grantAllowedTables == null ? null : List.copyOf(grantAllowedTables);
        effectiveOperations = List.copyOf(effectiveOperations);
    }

    public boolean userOwned() {
        return grant != null;
    }
}
