package com.harrystation.ingest.grant;

import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.token.TableIdentity;
import java.util.List;

public record UserDataSourceResponse(
    String dataSourceId,
    String dataSourceName,
    boolean dataSourceEnabled,
    String grantId,
    long grantVersion,
    List<TableIdentity> allowedTables,
    List<DataOperation> allowedOperations,
    boolean allowTableInfo,
    List<DataOperation> effectiveAllowedOperations,
    boolean effectiveAllowTableInfo
) {
}
