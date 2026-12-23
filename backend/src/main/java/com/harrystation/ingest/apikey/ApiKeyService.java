package com.harrystation.ingest.apikey;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.PageResponse;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class ApiKeyService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int RAW_KEY_BYTES = 24;
    private static final int KEY_PREFIX_LENGTH = 12;

    private final ApiKeyRepository repository;
    private final DataSourceRepository dataSourceRepository;

    public ApiKeyService(ApiKeyRepository repository, DataSourceRepository dataSourceRepository) {
        this.repository = repository;
        this.dataSourceRepository = dataSourceRepository;
    }

    public List<ApiKeyResponse> list() {
        return repository.findAll().stream()
            .map(record -> ApiKeyResponse.from(record, parseAllowedTables(record.allowedTables()), null))
            .toList();
    }

    public PageResponse<ApiKeyResponse> page(
        int page,
        int pageSize,
        String sort,
        String direction,
        String name,
        Long dataSourceId,
        Boolean enabled
    ) {
        PageResponse<ApiKeyRecord> result = repository.page(
            page, pageSize, sort, direction, name, dataSourceId, enabled);
        return PageResponse.of(
            result.items().stream()
                .map(record -> ApiKeyResponse.from(
                    record, parseAllowedTables(record.allowedTables()), null))
                .toList(),
            result.total(),
            result.page(),
            result.pageSize());
    }

    public ApiKeyResponse create(ApiKeyCreateRequest request) {
        if (request.name() == null || request.name().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "API Key 名称不能为空");
        }
        if (request.dataSourceId() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "请选择数据源");
        }
        DataSourceRecord dataSource = dataSourceRepository.findById(request.dataSourceId())
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "数据源不存在"));
        if (!dataSource.allowedOperations().contains(DataOperation.INSERT)) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "数据源当前未允许 INSERT，不能创建启用中的 API Key");
        }
        List<String> allowedTables = normalizeTables(request.allowedTables());
        if (allowedTables.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "至少选择一张允许写入的表");
        }

        String rawKey = generateRawKey();
        ApiKeyRecord record = new ApiKeyRecord(
            null,
            request.name().trim(),
            request.dataSourceId(),
            sha256Hex(rawKey),
            rawKey.substring(0, Math.min(KEY_PREFIX_LENGTH, rawKey.length())),
            String.join(",", allowedTables),
            true,
            null,
            null
        );
        long id = repository.insert(record);
        ApiKeyRecord saved = repository.findById(id)
            .orElseThrow(() -> new IllegalStateException("API Key 创建后未能读取"));
        return ApiKeyResponse.from(saved, allowedTables, rawKey);
    }

    public ApiKeyResponse update(long id, ApiKeyUpdateRequest request) {
        ApiKeyRecord existing = repository.findById(id)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "API Key 不存在"));
        if (request.name() == null || request.name().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "API Key 名称不能为空");
        }
        List<String> allowedTables = normalizeTables(request.allowedTables());
        if (allowedTables.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "至少选择一张允许写入的表");
        }
        boolean finalEnabled = request.enabled() != null ? request.enabled() : existing.enabled();
        DataSourceRecord dataSource = dataSourceRepository.findById(existing.dataSourceId())
            .orElseThrow(() -> new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "API Key 绑定的数据源不存在"));
        if (finalEnabled && !dataSource.allowedOperations().contains(DataOperation.INSERT)) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "数据源当前未允许 INSERT，不能保留启用中的 API Key");
        }
        ApiKeyRecord updated = new ApiKeyRecord(
            existing.id(),
            request.name().trim(),
            existing.dataSourceId(),
            existing.keyHash(),
            existing.keyPrefix(),
            String.join(",", allowedTables),
            finalEnabled,
            existing.createdAt(),
            existing.updatedAt()
        );
        repository.update(updated);
        ApiKeyRecord saved = repository.findById(id)
            .orElseThrow(() -> new IllegalStateException("API Key 更新后未能读取"));
        return ApiKeyResponse.from(saved, allowedTables, null);
    }

    public void delete(long id) {
        repository.findById(id)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "API Key 不存在"));
        repository.deleteById(id);
    }

    public ApiKeyRecord authenticate(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "缺少 API Key");
        }
        ApiKeyRecord record = repository.findByKeyHash(sha256Hex(rawKey.trim()))
            .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "API Key 无效"));
        if (!record.enabled()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "API Key 已停用");
        }
        return record;
    }

    /**
     * Re-reads the authenticated key after queue admission so disable/delete or
     * allow-list changes apply to queued legacy work.
     */
    public ApiKeyRecord authenticateById(long id) {
        ApiKeyRecord record = repository.findById(id)
            .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "API Key 无效"));
        if (!record.enabled()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "API Key 已停用");
        }
        return record;
    }

    public List<String> allowedTables(ApiKeyRecord apiKey) {
        return parseAllowedTables(apiKey.allowedTables());
    }

    public String resolveAllowedTable(ApiKeyRecord apiKey, String requestedTable) {
        if (requestedTable == null || requestedTable.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "table 不能为空");
        }
        List<String> allowed = parseAllowedTables(apiKey.allowedTables());
        if (allowed.isEmpty()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "API Key 未授权任何表");
        }
        String target = requestedTable.trim();
        for (String table : allowed) {
            if (table.equalsIgnoreCase(target)) {
                return table;
            }
        }
        throw new ApiException(HttpStatus.FORBIDDEN, "API Key 无权写入表: " + target);
    }

    private static String generateRawKey() {
        byte[] bytes = new byte[RAW_KEY_BYTES];
        SECURE_RANDOM.nextBytes(bytes);
        return "ak_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    private static List<String> normalizeTables(List<String> tables) {
        if (tables == null) {
            return List.of();
        }
        LinkedHashMap<String, String> unique = new LinkedHashMap<>();
        for (String table : tables) {
            if (table == null) {
                continue;
            }
            String trimmed = table.trim();
            if (!trimmed.isEmpty()) {
                unique.putIfAbsent(trimmed.toLowerCase(Locale.ROOT), trimmed);
            }
        }
        return new ArrayList<>(unique.values());
    }

    private static List<String> parseAllowedTables(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        LinkedHashMap<String, String> unique = new LinkedHashMap<>();
        for (String part : csv.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                unique.putIfAbsent(trimmed.toLowerCase(Locale.ROOT), trimmed);
            }
        }
        return new ArrayList<>(unique.values());
    }
}
