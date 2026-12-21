package com.harrystation.ingest.apikey;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record ApiKeyCreateRequest(
    @NotBlank(message = "API Key 名称不能为空")
    @Size(max = 128, message = "API Key 名称不能超过 128 个字符")
    String name,

    @NotNull(message = "请选择数据源")
    Long dataSourceId,

    @NotEmpty(message = "至少选择一张允许写入的表")
    List<String> allowedTables
) {
}
