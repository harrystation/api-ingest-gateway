package com.harrystation.ingest.common;

import java.util.List;

public record PageResponse<T>(
    List<T> items,
    long total,
    int page,
    int pageSize,
    int totalPages
) {
    public static <T> PageResponse<T> of(
        List<T> items,
        long total,
        int page,
        int pageSize
    ) {
        int totalPages = total == 0 ? 0 : (int) ((total + pageSize - 1) / pageSize);
        return new PageResponse<>(items, total, page, pageSize, totalPages);
    }
}
