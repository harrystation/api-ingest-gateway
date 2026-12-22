# 驱动与数据源管理 API（Step 2）

状态：Step 2 实现契约；管理端 API 使用管理员 JWT（`Authorization: Bearer`）。  
相关代码：`com.harrystation.ingest.driver`、`com.harrystation.ingest.datasource`、`com.harrystation.ingest.metadata`。

## 1. JDBC 驱动

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/admin/jdbc-drivers` | 列表（内置 + 上传） |
| GET | `/api/admin/jdbc-drivers/{id}` | 详情 |
| POST | `/api/admin/jdbc-drivers/upload` | multipart 上传 jar |
| PUT | `/api/admin/jdbc-drivers/{id}` | 修改 name / enabled |
| DELETE | `/api/admin/jdbc-drivers/{id}` | 删除上传驱动；被引用或内置时拒绝 |

上传 multipart 字段：

| 字段 | 说明 |
|---|---|
| `file` | `.jar` 文件；大小受 `driver.upload.max-size-mb` 限制 |
| `code` | 2-32 位小写字母开头，仅小写字母、数字、`_`、`-`；唯一 |
| `name` | 显示名 |
| `driverClass` | 实现 `java.sql.Driver` 的类名 |
| `versionLabel` | 可选版本说明 |

安全规则：

- 上传并加载 JDBC jar 等价于让管理员侧执行任意 Java 代码；仅可信管理员可上传，系统不把上传校验当作安全沙箱。
- 仅管理员可上传；文件写入 `app.storage.root` 下的受控目录，路径由 `storage.jdbc-dir` 配置；目录必须仍在 storage root 内。
- 生成随机文件名存储，原始文件名只作为元数据并取 basename；不能通过文件名穿越目录。
- 校验扩展名、实际字节大小、ZIP 结构以及 jar 中是否存在声明的 driverClass。
- 每个版本使用独立 `DriverClassLoader`（JDK/Jakarta 类父优先，驱动类 jar 优先），不向全局 `DriverManager` 注册。
- 删除被数据源引用的驱动返回 409 `DRIVER_IN_USE`；内置驱动不能删除（409 `BUILTIN_DRIVER`）。
- 删除驱动前先驱逐使用它的连接池并关闭 classloader；然后删除元数据记录和受控文件。

驱动响应字段：

`id`, `code`, `name`, `driverClass`, `versionLabel`, `builtin`, `enabled`, `lifecycleStatus`, `jarFileName`, `jarSizeBytes`, `jarSha256`, `createdAt`, `updatedAt`。

响应不返回服务器上的实际存储路径。

## 2. 数据源

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/admin/datasources` | 列表 |
| GET | `/api/admin/datasources/{id}` | 详情 |
| POST | `/api/admin/datasources` | 创建 |
| PUT | `/api/admin/datasources/{id}` | 更新（乐观锁） |
| DELETE | `/api/admin/datasources/{id}` | 删除；被 token/模板/旧 key 引用时拒绝 |
| POST | `/api/admin/datasources/test` | 测试未保存的连接参数 |
| POST | `/api/admin/datasources/{id}/test` | 测试已保存的数据源 |
| GET | `/api/admin/datasources/{id}/tables` | 列出真实表元数据；可选 `catalog`、`schema` 查询参数 |
| GET | `/api/admin/datasources/{id}/columns` | 列出真实列元数据；必填 `table`，可选 `catalog`、`schema` |

`DataSourceRequest` 字段：

| 字段 | 说明 |
|---|---|
| `name` | 唯一名称；创建必填 |
| `driverId` | 驱动 id；创建必填；必须存在且 enabled |
| `jdbcUrl` | 完整 JDBC URL；创建必填；不能内嵌已识别的用户名/密码（userinfo、password/passwd/pwd 参数、Oracle thin `user/password@`），请使用 username/password 字段 |
| `username` | 数据库用户名 |
| `password` | 明文密码；仅用于创建或 `passwordAction=REPLACE`，不存储、不返回 |
| `passwordAction` | 更新时使用：`KEEP`（默认）或 `REPLACE`；`REPLACE` 需要提供 `password`；`KEEP` 同时带 `password` 返回 400 |
| `version` | 更新必填；必须等于当前 version，成功后递增；冲突返回 409 `VERSION_CONFLICT` |
| `writePolicy` | `REQUIRE_TRANSACTION`（默认）或 `ALLOW_NON_TRANSACTIONAL` |
| `poolMax` / `poolMin` | Hikari 连接池范围；`poolMax` 1-100，`poolMin` 0-`poolMax`；为空取配置默认值/保留旧值 |
| `maxConcurrency` | 单源并发上限，1-`poolMax` |
| `connectionTimeoutMs` | 连接超时 500-60000 ms；默认 3000 |
| `timezone` | 目标库时区，可选 |
| `enabled` | 是否启用；默认 true |

更新语义：

- 非密码字段为 `null` 时保留现有值；`version` 不允许缺省。
- 数据源更新成功后发布新池并停止旧池新租约；创建/更新不自动执行目标连接测试，需显式调用 test 接口。
- 密码使用 AES-GCM 加密存储；响应只返回 `hasPassword`，绝不返回明文或密文。
- 创建/更新/测试连接时拒绝**已识别**的 JDBC URL 内嵌凭据，错误为 400 `VALIDATION_ERROR`。历史遗留行的 URL 若已含嵌入凭据，读取时由 `JdbcUrlPolicy` 脱敏为 `***`（例如 `user:***@host`、`PASSWORD=***`）；连接时仍使用数据库中的原始 URL。
- 上述识别是有限规则集合（userinfo、`password`/`passwd`/`pwd` 参数、Oracle thin `user/password@`），不是完整 JDBC URL 语法解析器；驱动私有 URL 形式可能不在识别范围内，管理员仍应使用独立的 username/password 字段。
- 数据源删除前检查 `api_token`、`endpoint_template`、旧 `api_key` 引用；有引用返回 409 `DATASOURCE_IN_USE` 和引用计数。
- 数据源连接使用 HikariCP + 已加载的目标 `Driver` 实例；连接关闭在 try-with-resources 中完成。
- **连接池安全发布**：更新数据源时先构造候选池；**候选池构造失败**（配置校验、驱动加载、Hikari 初始化阶段）不修改数据库记录、不关闭旧池。由于使用 `initializationFailTimeout=-1`，候选池构造成功不代表目标库一定可连接；连接失败仍可能在首次取连接时暴露，此时不影响已有在途租约，但不能承诺自动保留旧配置。
- **生命周期版本与租约协调**：每个数据源有独立的生命周期锁和单调递增的已发布配置版本；读取配置、校验启停状态、创建候选池、发布当前池和增加租约都在同一把数据源锁内完成。请求在锁外读取的旧配置快照在锁内会以数据库当前行和版本重新校验，过期快照不得覆盖新版本，数据源停用后旧快照不能重建池。更新数据源的数据库写入、候选池发布和版本更新在同一数据源生命周期内完成。
- **候选池发布顺序**：候选池带目标版本；只有版本高于该数据源已发布版本才能成为当前池，`activate` 不会用旧版本覆盖新版本。数据库乐观锁仍负责拒绝过期写请求。
- **停用与驱动协调**：数据源停用/删除会停止新租约并在途租约归还后关闭旧池；驱动停用按驱动维度的读写协调阻止新的数据请求/数据源更新，再退休该驱动当前池，等旧池全部排空后关闭驱动 classloader。驱动删除要求没有数据源引用且没有在途池。
- 表/列元数据来自 `DatabaseMetaData`；表默认取连接当前 catalog/schema，可用查询参数覆盖；列返回真实类型、精度、可空、默认值、自增/生成列标记。
- `DatabaseMetaData` 的 schema/table 参数是搜索模式；实现会转义 `%`、`_` 和转义符，并在结果中按 catalog/schema/table 精确二次过滤，避免 `AI_SCORE` 匹配到 `AIXSCORE` 或相似 schema 的列。

数据源响应字段：

`id`, `name`, `driverId`, `driverCode`, `driverName`, `jdbcUrl`, `username`, `hasPassword`, `writePolicy`, `poolMax`, `poolMin`, `maxConcurrency`, `connectionTimeoutMs`, `timezone`, `enabled`, `version`, `createdAt`, `updatedAt`。

## 3. 元数据响应

```json
{
  "tables": [
    {"catalog": "STEP2_TARGET", "schema": "PUBLIC", "table": "STEP2_TEST", "type": "BASE TABLE"}
  ],
  "truncated": false
}
```

```json
{
  "columns": [
    {
      "columnName": "NAME",
      "typeName": "CHARACTER VARYING",
      "sqlType": 12,
      "columnSize": 100,
      "decimalDigits": null,
      "nullable": true,
      "defaultValue": null,
      "autoIncrement": false,
      "generated": false,
      "ordinalPosition": 2
    }
  ]
}
```

## 4. Step 2 相关错误码

| HTTP | code | 场景 |
|---|---|---|
| 400 | `VALIDATION_ERROR` | 字段/格式/配置范围错误，`KEEP` 同时带密码等 |
| 400 | `INVALID_DRIVER_JAR` | 非 jar、ZIP 结构异常、jar 中无声明 driverClass |
| 404 | `NOT_FOUND` | 驱动/数据源不存在 |
| 409 | `ALREADY_EXISTS` | code/name 已存在 |
| 409 | `DRIVER_IN_USE` / `DATASOURCE_IN_USE` | 被引用禁止删除 |
| 409 | `BUILTIN_DRIVER` | 尝试删除内置驱动 |
| 409 | `VERSION_CONFLICT` | 数据源乐观锁冲突 |
| 413 | `PAYLOAD_TOO_LARGE` | 驱动 jar 超过上限 |
| 422 | `DRIVER_DISABLED` / `DRIVER_LOAD_FAILED` / `DRIVER_NOT_CONFIGURED` | 驱动不可用 |
| 422 | `CONNECTION_FAILED` | 连接测试/建池失败；带 SQLState/vendorCode |
| 422 | `METADATA_READ_FAILED` | 读取真实表列元数据失败；带 SQLState/vendorCode |
| 500 | `STORAGE_ERROR` / `STORAGE_CONFIG_ERROR` | 服务端驱动文件存储失败 |

连接失败和元数据失败响应不包含 JDBC URL、密码、SQL 或驱动堆栈；详细诊断在服务端日志中。
