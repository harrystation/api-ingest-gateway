package com.harrystation.ingest.driver;

import com.harrystation.ingest.audit.AdminAuditService;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.PageResponse;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.datasource.DataSourceRegistry;
import com.harrystation.ingest.datasource.DataSourceRepository;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class JdbcDriverService {

    private static final Logger log = LoggerFactory.getLogger(JdbcDriverService.class);
    private static final Pattern CODE_PATTERN = Pattern.compile("[a-z][a-z0-9_-]{1,31}");
    private static final int MAX_ORIGINAL_NAME_LENGTH = 255;

    private final JdbcDriverRepository driverRepository;
    private final PluginFileRepository pluginFileRepository;
    private final JdbcDriverRegistry driverRegistry;
    private final DataSourceRepository dataSourceRepository;
    private final DataSourceRegistry dataSourceRegistry;
    private final SystemConfigService configService;
    private final Path storageRoot;
    private final String activeDriverDirectory;
    private final AdminAuditService auditService;

    public JdbcDriverService(
        JdbcDriverRepository driverRepository,
        PluginFileRepository pluginFileRepository,
        JdbcDriverRegistry driverRegistry,
        DataSourceRepository dataSourceRepository,
        DataSourceRegistry dataSourceRegistry,
        SystemConfigService configService,
        @Value("${app.storage.root:./data}") String storageRoot,
        AdminAuditService auditService
    ) {
        this.driverRepository = driverRepository;
        this.pluginFileRepository = pluginFileRepository;
        this.driverRegistry = driverRegistry;
        this.dataSourceRepository = dataSourceRepository;
        this.dataSourceRegistry = dataSourceRegistry;
        this.configService = configService;
        this.storageRoot = Path.of(storageRoot).toAbsolutePath().normalize();
        this.activeDriverDirectory = configService.getString(ConfigKeys.STORAGE_JDBC_DIR, "plugins/jdbc");
        this.auditService = auditService;
    }

    public List<DriverResponse> list() {
        return driverRepository.findAll().stream().map(this::toResponse).toList();
    }

    public PageResponse<DriverResponse> page(
        int page,
        int pageSize,
        String sort,
        String direction,
        String code,
        String name,
        Boolean enabled
    ) {
        PageResponse<JdbcDriverRecord> result = driverRepository.page(
            page, pageSize, sort, direction, code, name, enabled);
        return PageResponse.of(
            result.items().stream().map(this::toResponse).toList(),
            result.total(),
            result.page(),
            result.pageSize());
    }

    public DriverResponse get(long id) {
        return toResponse(requireDriver(id));
    }

    private DriverResponse toResponse(JdbcDriverRecord record) {
        return DriverResponse.from(record, dataSourceRepository.countByDriverId(record.id()));
    }

    public DriverResponse upload(
        MultipartFile file,
        String rawCode,
        String rawName,
        String rawDriverClass,
        String rawVersionLabel,
        Long uploadedBy
    ) {
        String code = rawCode == null ? "" : rawCode.trim();
        if (!CODE_PATTERN.matcher(code).matches()) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "驱动 code 需为 2-32 位小写字母、数字、下划线或短横线，且以字母开头");
        }
        String name = requireText(rawName, "驱动名称不能为空", 128);
        String driverClass = requireText(rawDriverClass, "driverClass 不能为空", 255);
        String versionLabel = rawVersionLabel == null || rawVersionLabel.isBlank()
            ? null
            : requireText(rawVersionLabel, "版本不能为空", 64);
        if (file == null || file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "请上传 JDBC 驱动 jar");
        }
        if (driverRepository.findByCode(code).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_EXISTS", "驱动 code 已存在");
        }
        String originalName = safeOriginalName(file.getOriginalFilename());
        if (!originalName.toLowerCase().endsWith(".jar")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "仅支持 .jar 驱动文件");
        }
        long maxBytes = (long) configService.getInt(ConfigKeys.DRIVER_UPLOAD_MAX_SIZE_MB, 50) * 1024L * 1024L;
        if (file.getSize() > maxBytes) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE", "驱动 jar 超过上传大小上限");
        }

        Path directory = driverDirectory();
        Path temp = null;
        Path finalPath = null;
        try {
            Files.createDirectories(directory);
            temp = Files.createTempFile(directory, ".upload-", ".jar");
            String sha256 = writeBounded(file.getInputStream(), temp, maxBytes);
            validateJarStructure(temp, driverClass);
            driverRegistry.validateJar(temp, driverClass);
            finalPath = directory.resolve(UUID.randomUUID() + ".jar");
            moveAtomically(temp, finalPath);
            temp = null;

            long pluginFileId = pluginFileRepository.insert(
                "JDBC_DRIVER",
                originalName,
                finalPath.toString(),
                Files.size(finalPath),
                sha256,
                uploadedBy);
            long driverId;
            try {
                driverId = driverRepository.insert(code, name, driverClass, pluginFileId, versionLabel);
            } catch (RuntimeException ex) {
                pluginFileRepository.deleteById(pluginFileId);
                deleteQuietly(finalPath);
                throw ex;
            }
            log.info("Uploaded JDBC driver id={}, code={}", driverId, code);
            DriverResponse response = toResponse(requireDriver(driverId));
            auditService.noteSuccess(
                "DRIVER_UPLOAD",
                "jdbc_driver",
                Long.toString(driverId),
                "code=" + code + ", name=" + name);
            return response;
        } catch (IOException ex) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "STORAGE_ERROR", "驱动文件保存失败");
        } catch (RuntimeException ex) {
            deleteQuietly(finalPath);
            throw ex;
        } finally {
            if (temp != null) {
                deleteQuietly(temp);
            }
        }
    }

    public DriverResponse update(long id, UpdateDriverRequest request) {
        JdbcDriverRecord existing = requireDriver(id);
        if (request == null || (request.name() == null && request.enabled() == null)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "至少提供一个修改字段");
        }
        String name = request.name() == null
            ? existing.name()
            : requireText(request.name(), "驱动名称不能为空", 128);
        boolean enabled = request.enabled() == null ? existing.enabled() : request.enabled();
        dataSourceRegistry.withDriverWriteLock(id, () -> {
            driverRepository.updateNameAndEnabled(id, name, enabled);
            if (!enabled) {
                // Stop new leases and retire current pools while the driver
                // write lock blocks new data-plane leases for this driver.
                dataSourceRegistry.retireByDriverLocked(id);
            }
        });
        DriverResponse response = get(id);
        auditService.noteSuccess(
            "DRIVER_UPDATE",
            "jdbc_driver",
            Long.toString(id),
            "code=" + existing.code() + ", name=" + response.name()
                + ", enabled=" + response.enabled());
        return response;
    }

    public void delete(long id) {
        JdbcDriverRecord existing = requireDriver(id);
        if (existing.builtin()) {
            throw new ApiException(HttpStatus.CONFLICT, "BUILTIN_DRIVER", "内置驱动不能删除");
        }
        dataSourceRegistry.withDriverWriteLock(id, () -> {
            long dataSources = dataSourceRepository.countByDriverId(id);
            if (dataSources > 0) {
                throw new ApiException(
                    HttpStatus.CONFLICT,
                    "DRIVER_IN_USE",
                    "驱动仍被数据源引用",
                    null,
                    null,
                    null,
                    Map.of("dataSources", dataSources));
            }
            dataSourceRegistry.retireByDriverLocked(id);
            if (!dataSourceRegistry.awaitPoolsDrained(id, 5000)) {
                throw new ApiException(
                    HttpStatus.CONFLICT,
                    "DRIVER_IN_USE",
                    "驱动仍有在途连接，请等待事务结束后重试");
            }
            driverRegistry.evict(id);
            driverRepository.deleteById(id);
            if (existing.jarFileId() != null) {
                pluginFileRepository.deleteById(existing.jarFileId());
            }
            if (existing.jarStoredPath() != null) {
                deleteQuietly(Path.of(existing.jarStoredPath()));
            }
            auditService.noteSuccess(
                "DRIVER_DELETE",
                "jdbc_driver",
                Long.toString(id),
                "code=" + existing.code() + ", name=" + existing.name());
        });
    }

    private JdbcDriverRecord requireDriver(long id) {
        return driverRepository.findById(id)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "驱动不存在"));
    }

    public String activeDriverDirectory() { return activeDriverDirectory; }

    private Path driverDirectory() {
        String configured = activeDriverDirectory;
        Path directory = storageRoot.resolve(configured).normalize();
        if (!directory.startsWith(storageRoot)) {
            throw new ApiException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "STORAGE_CONFIG_ERROR",
                "驱动存储目录配置无效",
                null,
                null,
                null,
                null);
        }
        return directory;
    }

    private static String writeBounded(InputStream input, Path target, long maxBytes) throws IOException {
        MessageDigest digest = sha256();
        long total = 0;
        try (InputStream in = input; OutputStream out = Files.newOutputStream(target)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new ApiException(
                        HttpStatus.PAYLOAD_TOO_LARGE,
                        "PAYLOAD_TOO_LARGE",
                        "驱动 jar 超过上传大小上限");
                }
                digest.update(buffer, 0, read);
                out.write(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void validateJarStructure(Path jarPath, String driverClass) throws IOException {
        String entryName = driverClass.replace('.', '/') + ".class";
        boolean classPresent = false;
        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entryName.equals(entry.getName())) {
                    classPresent = true;
                }
            }
        } catch (java.util.zip.ZipException ex) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "INVALID_DRIVER_JAR",
                "驱动 jar 结构不合法");
        }
        if (!classPresent) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "INVALID_DRIVER_JAR",
                "驱动 jar 中不存在声明的 driverClass");
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    private static String requireText(String raw, String message, int maxLength) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
        }
        if (value.length() > maxLength) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "字段长度超过上限");
        }
        return value;
    }

    private static String safeOriginalName(String raw) {
        String fallback = "driver.jar";
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String normalized = raw.replace('\\', '/');
        String base = normalized.substring(normalized.lastIndexOf('/') + 1).trim();
        if (base.isEmpty()) {
            return fallback;
        }
        if (base.length() > MAX_ORIGINAL_NAME_LENGTH) {
            base = base.substring(0, MAX_ORIGINAL_NAME_LENGTH);
        }
        return base;
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
            Files.move(source, target);
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            log.warn("Failed to delete driver file {}", path.getFileName());
        }
    }
}
