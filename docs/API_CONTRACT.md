# ai-ingest-gateway V1.1 接口契约（第 1 步冻结稿）

状态：Step 1 冻结。后续实现（Step 2–8）以此为准；如必须修改，先记录契约变更再改代码。Step 5 已按本契约实现 JSON 的 INSERT/SELECT/UPDATE/DELETE 完整基础 CRUD；Step 4 最小链路及 review 修复见 [docs/STEP4_ACCEPTANCE.md](STEP4_ACCEPTANCE.md) 和 [docs/STEP4_REVIEW_FIXES.md](STEP4_REVIEW_FIXES.md)，Step 5 交付记录见 [docs/STEP5_ACCEPTANCE.md](STEP5_ACCEPTANCE.md)。
架构基线：[docs/ARCHITECTURE_BLUEPRINT.md](ARCHITECTURE_BLUEPRINT.md)  
DTO 代码目录：`backend/src/main/java/com/harrystation/ingest/data/dto/`  
Step 2 驱动/数据源管理接口：[docs/DRIVER_DATASOURCE_API.md](DRIVER_DATASOURCE_API.md)
Step 3 认证、用户、机器 Token、驱动/数据源 OpenAPI：[docs/openapi.yaml](openapi.yaml)

## 1. 通用约定

- 数据接口：`POST /api/v1/data`。
- 机器 token 放在 `Authorization: Bearer <token>`；兼容旧 `/api/insert` 才使用 `X-API-Key`。
- 请求/响应均为 UTF-8 JSON。
- 服务端为每个请求生成 `traceId`，同时返回响应头 `X-Trace-Id`；错误响应也带 `traceId`。
- 客户端可传 `requestId`（1–128 个字符）。未传时服务端生成并返回；`requestId` **仅用于追踪，不做幂等去重**。
- 两个请求即使 `requestId` 相同也分别执行；写操作禁止由网关自动重试。
- 未知字段、不适用字段、类型错误、超过限制均按契约拒绝，不能静默忽略。

## 2. 数据 API 请求 DTO

`DataRequest`（对应 `com.harrystation.ingest.data.dto.DataRequest`）：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `requestId` | string | 否 | 1–128 字符；省略则生成 |
| `operation` | enum | 是 | `INSERT` / `SELECT` / `UPDATE` / `DELETE`，大小写敏感 |
| `table` | string | 是 | 目标表名；必须在 token 的允许表清单内，并通过真实元数据定位 |
| `catalog` | string | 否 | 可选 catalog；与 `schema`、`table` 一起定位真实对象 |
| `schema` | string | 否 | 可选 schema |
| `rows` | object 数组 | INSERT 必填 | 非空；元素为“列名 → 值”的对象 |
| `columns` | string 数组 | SELECT 必填 | 非空；不允许 `*`、函数、表达式 |
| `values` | object | UPDATE 必填 | 非空；“列名 → 新值” |
| `where` | `WhereCondition[]` | 视操作 | 见条件语法；UPDATE/DELETE 必填非空；SELECT 可省略 |
| `limit` | integer | 否 | 仅 SELECT；默认 100，最大 1000 |

### 2.1 操作字段规则

| 操作 | 必须 | 可选 | 必须拒绝/视为非法的字段 |
|---|---|---|---|
| INSERT | `rows` | `requestId`、`catalog`、`schema` | `columns`、`values`、`where`、`limit` |
| SELECT | `columns` | `requestId`、`catalog`、`schema`、`where`、`limit` | `rows`、`values` |
| UPDATE | `values`、非空 `where` | `requestId`、`catalog`、`schema` | `rows`、`columns`、`limit` |
| DELETE | 非空 `where` | `requestId`、`catalog`、`schema` | `rows`、`columns`、`values`、`limit` |

- 不适用于该操作的字段允许省略或显式为 `null`；只要出现非 `null` 值即返回 400。
- INSERT `rows` 默认最多 1000 行（`data.max-insert-rows`）；所有行首版必须使用**相同字段集合**；省略列使用数据库默认值，显式 `null` 与省略严格区分。
- INSERT 中未知列、生成的不可写列、按驱动标识符规则解析后判定的重复列返回 400；大小写语义遵循实际数据库/驱动元数据，不能一律忽略大小写；有必填且无默认值但缺失的列返回 400。
- UPDATE 的 `values` 不得包含真实主键列；未知列/生成列返回 400。
- UPDATE/DELETE 的 `where` 不能为空；不要求完整主键；0 行受影响仍返回 200。
- DELETE 首版是物理删除。
- SELECT 不提供 offset/page/sort/count；返回顺序不保证；按 `limit+1` 判定 `truncated` 并只返回 `limit` 行。
- 不允许任意 SQL、DDL、JOIN、函数表达式、存储过程、跨库事务。

### 2.2 条件语法

`WhereCondition`（对应 `WhereCondition`）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `column` | string | 必须是真实列；在 token 允许表内校验 |
| `op` | enum | `eq` / `in` / `isNull` / `isNotNull`，大小写敏感 |
| `value` | JSON 值 | `eq` 时必填且不能是 `null` |
| `values` | JSON 数组 | `in` 时必填且非空、不能含 `null` 元素 |

- `where` 是数组，数组项按 **AND** 连接；不支持 OR、NOT、嵌套分组、子查询、原生 SQL 字符串或表达式。
- `isNull` / `isNotNull` 不允许携带 `value` 或 `values`。
- 首版每个请求最多 20 个条件，单个 `in` 最多 100 个值，总绑定参数最多 500。
- `eq`/`in` 的值绑定到 PreparedStatement，不进入 SQL 文本。
- 条件中的列必须在 target 表元数据存在；列名按驱动规则匹配后再使用，不能执行客户端传入的 SQL 片段。

### 2.3 列/值类型

- 绑定按真实 JDBC 类型转换；整数检查范围，DECIMAL 按精度/scale 检查，布尔只接受明确布尔值；日期/时间按数据源时区配置解析。
- 大整数、DECIMAL 结果序列化为 JSON 字符串，避免 JavaScript 精度丢失。
- 二进制、LOB、复杂类型首版默认不开放；需要时返回 422 `TYPE_UNSUPPORTED`。
- 值一律参数化绑定；标识符只能来自数据库元数据或经白名单校验的名称。

### 2.4 严格解析与后续校验的边界

Step 4 的 JSON 输入插件必须复用 `com.harrystation.ingest.data.parse.DataRequestJsonParser`，不能改用 Spring Boot 默认的宽松 `ObjectMapper`；解析器保持在后端模块，不提前移入 SPI API。生产解析只使用 `parse(byte[])` 这一字节入口，不提供字符串宽容入口。

**严格解析器（return 400 `VALIDATION_ERROR`）负责：**

- 非法 UTF-8 字节（必须报错，不能替换为 `�` 后继续）；
- 未知顶层字段、未知 `where` 字段；
- 重复 JSON key（顶层及嵌套对象）；
- 非法 `operation` / `where.op` 枚举字符串或大小写不匹配（如 `insert`、`EQ`）；
- JSON 类型错误，包括把浮点数或字符串用在整数字段（如 `limit: 100.0`、`limit: "100"`）；
- 尾随 token、非法 JSON/JSON 结构。

**后续 validator（同样按对应错误码拒绝）负责：**

- 缺少操作必需字段、必需字段为空数组/空对象；
- 不适用于当前操作的非 `null` 字段（例如 INSERT 带 `where`）；
- `where` 的 `value` / `values` 组合规则、类型不兼容、数量/参数上限；
- INSERT 行字段集合相同、必填列、未知/生成/重复列；
- SELECT 列白名单，UPDATE 主键/生成列限制，UPDATE/DELETE 非空 `where`；
- token 允许表/操作、插件支持操作、目标表/列真实元数据和权限；
- 事务策略、队列/并发、执行限额。

因此，例如 UPDATE 缺少 `where` 时解析器会成功解析（`where=null`），validator 必须返回 400 `WHERE_REQUIRED`；解析器不会代做授权或语义校验。

## 3. 成功响应

统一外层（`ApiDataResponse`）：

```json
{
  "code": "OK",
  "message": "ok",
  "traceId": "server-trace",
  "requestId": "run-001",
  "data": {}
}
```

- `requestId`：请求提供则原样返回，未提供则返回服务端生成值。
- `data` 按操作使用下面结果类型：`OperationResults.InsertResult` / `SelectResult` / `MutationResult`。

### INSERT

```json
{
  "code": "OK",
  "message": "ok",
  "traceId": "t1",
  "requestId": "run-1",
  "data": {
    "operation": "INSERT",
    "table": "ai_score",
    "inputRows": 1,
    "affectedRows": 1,
    "affectedRowsReliable": true,
    "transactional": true
  }
}
```

- 驱动批量结果含 `SUCCESS_NO_INFO` 时：`affectedRows` 为 `null`，`affectedRowsReliable=false`，不伪造计数。
- `transactional` 必须反映实际事务保证（`true` / `false`）。

### SELECT

```json
{
  "code": "OK",
  "message": "ok",
  "traceId": "t2",
  "requestId": "generated-2",
  "data": {
    "operation": "SELECT",
    "table": "ai_score",
    "rows": [{"user_id": "1001", "score": "92.5"}],
    "returnedRows": 1,
    "truncated": false
  }
}
```

- SELECT 按真实列类型显式转换：BIGINT、DECIMAL/NUMERIC 序列化为 JSON 字符串；日期时间使用 ISO 字符串；二进制、LOB 和复杂类型返回 422 `TYPE_UNSUPPORTED`。
- SELECT 读取 `limit+1` 行判断 `truncated`；文本列通过字符流分块有界读取，行和最终响应使用带上限的计数输出。查询结果或加上统一响应外壳后的 JSON 超过 `data.select.max-response-bytes` 时返回完整错误 422 `RESPONSE_TOO_LARGE`，不输出半截 JSON。
- 应用限额只约束网关实际读取、保留和序列化的内容；JDBC 驱动仍可能按自身 fetch/buffer 策略预取行或字段，`setFetchSize` 只是提示，不能保证驱动内部峰值内存也受该预算控制。

### UPDATE / DELETE

```json
{
  "code": "OK",
  "message": "ok",
  "traceId": "t3",
  "requestId": "generated-3",
  "data": {
    "operation": "UPDATE",
    "table": "ai_score",
    "affectedRows": 1,
    "affectedRowsReliable": true,
    "transactional": true
  }
}
```

DELETE 的 `operation` 为 `DELETE`。写操作为 0 行受影响时仍为成功响应。

## 4. 错误响应

顶层错误 DTO（`com.harrystation.ingest.common.ErrorResponse`）：

```json
{
  "code": "TARGET_CONSTRAINT_VIOLATION",
  "message": "目标数据库约束冲突：重复键值已隐藏",
  "traceId": "t5",
  "requestId": "run-5",
  "sqlState": "23000",
  "vendorCode": 1062,
  "details": {}
}
```

- `code` 为**字符串**；`message` 为可读、脱敏后的消息；`traceId` 总是返回。
- `requestId` 只在已解析/已有时返回；`sqlState`、`vendorCode` 来自根 SQLException；`details` 可选。
- 为空的字段在 JSON 中省略（`@JsonInclude(NON_NULL)`）。
- 数据库诊断保留在服务端受控日志；响应中不得出现 SQL、完整请求/结果、连接串、密码、token、堆栈。
- 旧 `/api/insert` 的错误响应保持旧的数值 `code` 结构，见第 9 节；新接口使用字符串 `code`。

### HTTP 与错误码

| HTTP | code | 场景 |
|---|---|---|
| 400 | `VALIDATION_ERROR` / `WHERE_REQUIRED` / `UNKNOWN_COLUMN` | 请求契约、缺少条件、未知字段 |
| 401 | `UNAUTHENTICATED` | token 无效/过期/端点不匹配 |
| 403 | `FORBIDDEN` / `REGISTRATION_DISABLED` | 无权限/注册关闭 |
| 404 | `NOT_FOUND` | 有效认证上下文下的对象不存在 |
| 409 | `VERSION_CONFLICT` / `TOKEN_CONFIG_CHANGED` / `TARGET_CONSTRAINT_VIOLATION` / `TARGET_DEADLOCK` | 版本/绑定配置冲突、约束、死锁 |
| 413/415 | `PAYLOAD_TOO_LARGE` / `UNSUPPORTED_MEDIA_TYPE` | 大小、Content-Type 与插件不匹配 |
| 422 | `TRANSACTION_UNSUPPORTED` / `ATOMIC_BATCH_UNSUPPORTED` / `TYPE_UNSUPPORTED` / `CAPABILITY_UNSUPPORTED` / `IDENTIFIER_UNSUPPORTED` / `METADATA_READ_FAILED` / `RESPONSE_TOO_LARGE` | 能力/类型/策略/目标标识/元数据/响应大小不支持 |
| 429 | `LOGIN_LOCKED` / `DATA_INTAKE_BUSY` / `DATA_INTAKE_MEMORY_LIMIT` / `DATA_QUEUE_FULL` / `DATA_QUEUE_TIMEOUT` / `DATA_QUEUE_MEMORY_LIMIT` | 登录锁定或接收/排队容量不足；附 Retry-After |
| 502 | `TARGET_SQL_ERROR` | 其他目标数据库错误 |
| 503 | `DATASOURCE_UNAVAILABLE` / `CONNECTION_POOL_TIMEOUT` / `SERVICE_DRAINING` / `TARGET_RESULT_UNCERTAIN` | 不可用、容量、提交结果不确定 |
| 504 | `TARGET_TIMEOUT` / `TARGET_LOCK_TIMEOUT` | 执行/锁等待超时 |
| 500 | `INTERNAL_ERROR` | 非预期服务端错误 |

## 5. 机器 token 与输入插件

- 机器 token 绑定：`data_source_id`、`input_plugin_code`（默认 `json`）、`allowed_tables`、`allowed_operations`、启用状态、可选过期时间；可记录 `source_endpoint_template_id`。
- `allowed_tables` 使用结构化身份 `{catalog, schema, table}`：省略或空白 catalog/schema 归一化为 `null`；数据库对象匹配按目标驱动的大小写规则进行，不使用通配符，同名表不会因省略 schema 而扩大权限。
- Step 4/5 执行链：授权表和请求表先由 `PhysicalTableResolver` 解析到同一个真实物理对象（catalog/schema/table 与驱动标识符规则），授权核对通过后才使用该对象的实际标识符生成 SQL。授权检查与执行不使用两套默认 catalog/schema 解析结果。工作线程在排队后重新读取 token 的启用、过期、撤销、允许表和允许操作；数据源或输入插件绑定变化时返回 409 `TOKEN_CONFIG_CHANGED`，避免沿用旧绑定。
- 服务在认证 token 后选择插件；客户端不能通过请求参数或请求头切换插件。
- Content-Type 必须与所选插件声明匹配；JSON 首版只接受 `application/json`，不匹配返回 415。
- endpoint 是可选的配置模板：创建 token 时从 endpoint 复制输入插件、数据源、允许表和允许操作；token 可独立编辑；运行期只以 token 为准；修改 endpoint 不会自动改变已发 token。
- 插件支持的操作必须覆盖 token 的 `allowed_operations`；否则创建/更新 token 返回 400。
- token 必须在每个请求上检查启用、过期、撤销状态；请求中不能通过其他参数扩大 token 权限。
- 旧 `/api/insert` 迁移到新 token 时默认只授予 `INSERT` 与 `json` 插件；旧明文 key 无法恢复，算法变化需重发。

## 6. 管理端认证配置（Step 3 已实现）

- 管理端使用 Spring MVC 拦截器 + JWT access token；默认 access 30 分钟，refresh 7 天，可配置。
- refresh token 只存哈希；放在 HttpOnly/Secure/SameSite=Strict cookie，路径 `/api/auth`；access token 由客户端放内存并用 `Authorization: Bearer` 发送。
- refresh/logout 校验允许的 Origin 和 CSRF：CSRF cookie 名 `csrf_token`，请求头 `X-CSRF-Token`；开发环境 `app.security.cookie-secure=false` 才允许 HTTP。
- 修改密码、重置密码、停用用户会递增 `token_version` 并撤销 refresh token；旧 access token 失效。角色/启停变更同样撤销 refresh token。
- 空库默认管理员 `admin/admin`，首次登录 `mustChangePassword=true`；生产通过环境变量覆盖初始凭据，旧库升级不重置既有密码。改密前只允许 me、改密、退出、refresh 和注册开关/公开配置等认证辅助端点；管理 API 返回 403 `PASSWORD_CHANGE_REQUIRED`。
- 注册默认关闭：`auth.registration.enabled=false`；开启后新用户角色固定为 `USER`，注册请求仅接受 username/password，角色注入被拒绝；关闭注册不影响已有用户登录。
- 登录失败限制：`auth.login.max-failures`（默认 5）达到后按 `auth.login.lock-minutes`（默认 15）锁定；用户名和客户端 IP 分别计数且均为有界内存缓存，成功登录清除相应计数；锁定返回 429 `LOGIN_LOCKED` 并带 `Retry-After`。
- refresh 轮换使用数据库事务，按用户行锁 + refresh 行锁串行化。消费旧 token 与创建新 token 同一事务：插入失败时旧 token 消费回滚；同一 token 并发刷新最多一次成功；重放已消费 token 会持久化撤销 family；密码修改、账号停用与刷新并发时不会重新发出旧会话。撤销 family 不随异常回滚。
- token 配置项：`auth.access-ttl-minutes`（30）、`auth.refresh-ttl-days`（7）、`auth.login.max-failures`（5）、`auth.login.lock-minutes`（15）。

## 7. 事务策略

数据源 `write_policy`：

| 策略 | 行为 |
|---|---|
| `REQUIRE_TRANSACTION`（默认） | 无法确认事务保证时拒绝写操作，返回 422 `TRANSACTION_UNSUPPORTED` |
| `ALLOW_NON_TRANSACTIONAL`（管理员显式启用） | 允许数据库支持的基础写入，但不承诺回滚或请求原子性 |

- 非事务模式每请求只允许一条 DML：单行 INSERT，或一次条件 UPDATE/DELETE；多行 INSERT 返回 422 `ATOMIC_BATCH_UNSUPPORTED`。
- 条件 UPDATE/DELETE 仍可能影响多行，不能因此宣称原子。
- 非事务模式响应和日志必须标记 `transactional:false`；中断/超时可能部分生效或结果不确定，不自动重试。
- 事务模式每请求一个目标本地事务；异常 rollback；commit 互联网中断/超时可能结果不确定，返回 503 `TARGET_RESULT_UNCERTAIN`，服务端记录 trace；不虚报回滚。
- 不能仅凭 JDBC `supportsTransactions` 判定具体表/引擎支持事务；管理员开启非事务模式必须确认风险。
- `requestId` 不用于首版防重；客户端应通过业务唯一键/查询核实结果后决定是否重试。

## 8. 并发与接收配置

- 数据面执行最大并发默认 10；每数据源默认 5；等待队列任务数默认 100，排队原始请求体总预算 64 MiB，等待超时 30 秒。
- 接收阶段独立有界并发默认 20，内存预算 64 MiB；按实际读取字节计量，不只看 Content-Length。
- 排队超时或队列满返回 429 并带 `Retry-After`；拒绝不能悄悄执行。
- 准入前只检查请求头/token/Content-Type 并读取有界原始请求体；JSON 解析、operation/table/条件/元数据校验在工作线程中进行；解析错误可能在排队后才返回。
- 队列同时限制任务数和请求体总字节；请求体不得无界缓存。
- 线程池使用独立有界执行器；Tomcat 释放请求线程；管理 API 不进入数据执行池。
- 单源默认最多执行 5 个，单源默认用不满全局 10；两个源可同时用满 10；工作线程等待连接也计入执行并发。
- 默认没有 JVM 级表锁；同表并发正确性由数据库事务、唯一约束、行锁、版本号/条件更新负责；线程池只解决容量和排队。
- 单实例本地并发不等于集群总并发；多实例需要数据库能力或另行治理。

## 9. 旧 `/api/insert` 基线

- 路由：`POST /api/insert`，请求头 `X-API-Key`。
- 请求：`{requestId?, table, insert_data: object|object[]}`。
- 成功响应保持旧结构：

```json
{"code":0,"message":"ok","requestId":"...","table":"...","rows":1,"affected":1}
```

- 错误响应保持旧数值 code 结构：`{"code":401,"message":"..."}`；由 legacy 异常处理器负责，不走新接口的字符串错误格式。
- Legacy 错误处理保留 HTTP 状态码；`ApiException.retryAfterSeconds` 存在时透传 `Retry-After` 响应头；框架客户端错误（例如不支持的 Content-Type 返回 415）不得被兜底成 500，响应仍使用旧数值 code。
- 旧接口继续使用旧 `api_key` 与旧 JSON 行兼容写入器，保证迁移期间既有客户端可用；Step 4 起旧接口也进入共享的 `DeferredResult` 有界执行池、物理表授权、元数据解析和事务策略路径。请求线程只完成 API Key/Content-Type 初检和有界原始请求体读取；版本、行字段分组和旧类型转换行为保留。
- Step 1 基线测试见 `backend/src/test/java/com/harrystation/ingest/LegacyInsertBaselineTests.java`；其中包括错误数值 code、415 媒体类型保留和 Retry-After 透传测试。

## 10. 冻结配置键

`system_config` 的键和默认值以 `V2__v11_foundation.sql` 初始化；实现代码通过 `ConfigKeys` 访问，不再散落字符串。关键值：

- `auth.registration.enabled=false`
- `auth.access-ttl-minutes=30`，`auth.refresh-ttl-days=7`
- `data.execution.max-concurrency=10`，`datasource.default-concurrency=5`
- `data.execution.queue-capacity=100`，`data.execution.queue-timeout-seconds=30`，`data.execution.queue-memory-mb=64`
- `data.intake.max-concurrent=20`，`data.intake.memory-mb=64`
- `data.max-json-bytes=5242880`，`data.max-insert-rows=1000`
- `data.select.default-limit=100`，`data.select.max-limit=1000`
- `data.statement-timeout-seconds=10`，`data.execution-budget-seconds=15`
- `log.call.retention-days=30`，`log.audit.retention-days=90`，`cleanup.batch-size=1000`
- `driver.upload.max-size-mb=50`，`storage.jdbc-dir=plugins/jdbc`
- 配置键集合见 `com.harrystation.ingest.config.ConfigKeys`。
