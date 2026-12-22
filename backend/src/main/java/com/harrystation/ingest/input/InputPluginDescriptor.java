package com.harrystation.ingest.input;

import com.harrystation.ingest.data.dto.DataOperation;
import java.util.List;

public record InputPluginDescriptor(
    String code,
    String name,
    String version,
    List<String> contentTypes,
    List<DataOperation> operations,
    String source
) {
}
