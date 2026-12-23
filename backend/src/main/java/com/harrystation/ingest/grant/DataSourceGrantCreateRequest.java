package com.harrystation.ingest.grant;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.token.TableIdentity;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = false)
public record DataSourceGrantCreateRequest(
    Long dataSourceId,
    List<TableIdentity> allowedTables,
    List<DataOperation> allowedOperations,
    Boolean allowTableInfo
) {
    @JsonAnySetter
    public void rejectUnknownField(String name, Object value) {
        throw new IllegalArgumentException("不支持的字段: " + name);
    }
}
