package com.harrystation.ingest.token;

import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.input.InputPluginDescriptor;
import java.util.List;

public record AuthenticatedApiToken(
    ApiTokenRecord record,
    List<TableIdentity> allowedTables,
    List<DataOperation> allowedOperations,
    InputPluginDescriptor plugin
) {
    public long dataSourceId() {
        return record.dataSourceId();
    }

    public String inputPluginCode() {
        return record.inputPluginCode();
    }
}
