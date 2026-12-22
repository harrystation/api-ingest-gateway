package com.harrystation.ingest.driver;

import jakarta.validation.constraints.Size;

public record UpdateDriverRequest(
    @Size(max = 128, message = "驱动名称不能超过 128 个字符") String name,
    Boolean enabled
) {
}
