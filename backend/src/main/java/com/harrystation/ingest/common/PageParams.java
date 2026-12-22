package com.harrystation.ingest.common;

import java.util.Set;

public record PageParams(
    int page,
    int pageSize,
    String sort,
    String direction
) {

    public static PageParams of(
        int page,
        int pageSize,
        String sort,
        String direction,
        Set<String> allowedSort,
        String defaultSort,
        String defaultDirection
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(pageSize, 100));
        String safeSort = sort == null || sort.isBlank() ? defaultSort : sort.trim();
        if (!allowedSort.contains(safeSort)) {
            throw new ApiException(
                org.springframework.http.HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "不支持排序字段: " + safeSort);
        }
        String safeDirection = direction == null || direction.isBlank()
            ? defaultDirection
            : direction.trim().toLowerCase();
        if (!"asc".equals(safeDirection) && !"desc".equals(safeDirection)) {
            throw new ApiException(
                org.springframework.http.HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "排序方向只能是 asc 或 desc");
        }
        return new PageParams(safePage, safeSize, safeSort, safeDirection);
    }

    public int offset() {
        return (page - 1) * pageSize;
    }

    public String orderBy(String column) {
        return column + ("asc".equals(direction) ? " ASC" : " DESC");
    }
}
