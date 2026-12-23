package com.harrystation.ingest.grant;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.token.TableIdentity;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = false)
public record DataSourceGrantUpdateRequest(
    List<TableIdentity> allowedTables,
    List<DataOperation> allowedOperations,
    Boolean allowTableInfo,
    Long version
) {
}
