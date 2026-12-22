package com.harrystation.ingest.datasource;

public record ConnectionTestResponse(
    String productName,
    String productVersion
) {
    public static ConnectionTestResponse from(ConnectionTestResult result) {
        return new ConnectionTestResponse(result.productName(), result.productVersion());
    }
}
