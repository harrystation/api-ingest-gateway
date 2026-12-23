package com.harrystation.ingest.grant;

import java.util.List;

public record UserDataSourceListResponse(
    List<UserDataSourceResponse> items
) {
}
