package com.harrystation.ingest.data.dto;

import java.util.List;
import java.util.Map;

public final class OperationResults {

    private OperationResults() {
    }

    public interface OperationResult {
        String operation();

        String table();
    }

    public record InsertResult(
        String operation,
        String table,
        int inputRows,
        Long affectedRows,
        Boolean affectedRowsReliable,
        boolean transactional
    ) implements OperationResult {
    }

    public record SelectResult(
        String operation,
        String table,
        List<Map<String, Object>> rows,
        int returnedRows,
        boolean truncated
    ) implements OperationResult {
    }

    public record MutationResult(
        String operation,
        String table,
        Long affectedRows,
        Boolean affectedRowsReliable,
        boolean transactional
    ) implements OperationResult {
    }
}
