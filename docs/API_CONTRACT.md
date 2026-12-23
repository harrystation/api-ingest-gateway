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
| 409 | `VERSION_CONFLICT` / `CLEANUP_RUNNING` / `TOKEN_CONFIG_CHANGED` / `TARGET_CONSTRAINT_VIOLATION` / `TARGET_DEADLOCK` | 版本/绑定配置冲突、清理任务并发、约束、死锁 |
| 413/415 | `PAYLOAD_TOO_LARGE` / `UNSUPPORTED_MEDIA_TYPE` | 大小、Content-Type 与插件不匹配 |
| 422 | `TRANSACTION_UNSUPPORTED` / `ATOMIC_BATCH_UNSUPPORTED` / `TYPE_UNSUPPORTED` / `CAPABILITY_UNSUPPORTED` / `IDENTIFIER_UNSUPPORTED` / `METADATA_READ_FAILED` / `RESPONSE_TOO_LARGE` | 能力/类型/策略/目标标识/元数据/响应大小不支持 |
| 429 | `LOGIN_LOCKED` / `DATA_INTAKE_BUSY` / `DATA_INTAKE_MEMORY_LIMIT` / `DATA_QUEUE_FULL` / `DATA_QUEUE_TIMEOUT` / `DATA_QUEUE_MEMORY_LIMIT` | 登录锁定或接收/排队容量不足；附 Retry-After |
| 502 | `TARGET_SQL_ERROR` | 其他目标数据库错误 |
| 503 | `DATASOURCE_UNAVAILABLE` / `CONNECTION_POOL_TIMEOUT` / `SERVICE_UNAVAILABLE` / `SERVICE_DRAINING` / `TARGET_RESULT_UNCERTAIN` | 不可用、容量、停机、提交结果不确定 |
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

- Step 6 已实现统一数据准入/调度：两个数据入口共用接收并发、接收内存、排队任务数、排队原始请求体、全局/单源执行许可、执行预算、取消和停机协议。管理 API 不进入数据执行池。
- 默认值：全局执行并发 10、每数据源并发 5、等待队列 100、排队超时 30 秒、排队原始请求体预算 64 MiB、接收并发 20、接收内存 64 MiB、单请求体 5 MiB、Retry-After 1 秒、执行预算 15 秒、HTTP 异步超时 50 秒、停机排空 30 秒。
- 接收阶段独立有界并发；接收内存按实际读取字节计量，Content-Length 只用于提前拒绝。无 Content-Length 的分块/流式请求仍受实际读取字节预算限制。单请求体超限返回 413；接收并发/内存不足分别返回 429 `DATA_INTAKE_BUSY` / `DATA_INTAKE_MEMORY_LIMIT`。
- 原始请求体从接收转移到排队时，intake 到 retained 的预算所有权在预算锁内一次性转移，不存在未计费窗口。retained 预算覆盖已入队和正在执行、尚未释放的原始请求体，直到 worker 结束/取消；因此它比“仅排队”更保守。它只约束原始请求体实际字节，不覆盖缓冲区扩容、复制、解析后对象图或 JDBC 驱动内部预取/缓冲，不能当作整个 JVM 堆上限。
- 排队任务数和原始请求体均有硬上限。队列满、排队内存不足、排队超时分别返回 429 `DATA_QUEUE_FULL`、`DATA_QUEUE_MEMORY_LIMIT`、`DATA_QUEUE_TIMEOUT`，均附 `Retry-After`。队列容量为 0 表示不排队：能立即执行则接收，否则 429。
- 准入前只检查请求头/token/Content-Type 并读取有界原始请求体；JSON 解析、operation/table/条件/元数据校验在工作线程中进行；解析错误可能在排队后才返回。
- 调度器对每个数据源维护独立 FIFO 等待队列，并在可执行源之间轮转；不承诺全局严格 FIFO。持续繁忙的源不能通过占用工作线程等待单源许可来饿死其他源。工作线程等待 Hikari 连接、元数据查询和业务 SQL 都计入执行并发；排队期间不获取目标 JDBC 连接。
- 单源并发不得超过该数据源 Hikari max；数据源服务拒绝非法 `maxConcurrency > poolMax`，调度器还会按 `min(maxConcurrency, poolMax)` 兜底。单源默认用不满全局 10；两个源可同时用满 10。
- 执行预算在 worker 真正开始时按单调时钟快照，覆盖连接、元数据、SQL 和提交处理，不包含排队时间；排队期限在成功入队时快照，修改不追溯已有任务。Statement 超时按剩余执行预算收紧。HTTP 超时/断开或执行预算到期时尽力取消 Statement；停机排空超时才额外尽力 abort 连接。取消/abort 在有界 executor 中执行，不阻塞调度锁、计时线程或 Tomcat 线程。
- 全局/单源执行许可不能被 HTTP 响应结束提前归还：worker 真正返回并完成清理后才释放。JDBC 驱动不响应取消时任务继续占用许可，不虚报结束。取消、超时、commit 存在竞态，超时写入可能已提交或结果不确定；取消/超时不等于回滚成功。
- 默认没有 JVM 级表锁；同表并发正确性由数据库事务、唯一约束、行锁、版本号/条件更新负责；线程池只解决容量和排队。禁止自动重试写操作。
- 配置生效规则：全局/排队超时/执行预算/重试/接收并发按新事件快照或动态读取；单源并发按数据源更新回调调整；队列容量、队列/接收内存、HTTP 异步超时需重启；Tomcat 线程参数是重启生效的部署属性。内部 `DataRuntimeService` 负责校验、持久化、restart-required 标记和状态/指标快照；本步不新增公开 HTTP 设置端点。进入停机 drain 后拒绝配置修改。
- 优雅停机先停数据准入，排队任务返回 503 `SERVICE_DRAINING`，在排空预算内等待已开始任务，超时后尽力取消/终止并记录仍未结束的任务，最后关闭目标连接池、驱动 classloader 和调度线程。队列中的 `DeferredResult` 会收到错误而非永久悬挂。容器终止宽限期必须大于实际排空预算 + 清理余量。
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
- 旧接口继续使用旧 `api_key` 与旧 JSON 行兼容写入器，保证迁移期间既有客户端可用；Step 4 起旧接口也进入共享的 `DeferredResult` 有界执行池、物理表授权、元数据解析和事务策略路径。请求线程只完成 API Key/Content-Type 初检和有界原始请求体读取；版本、行字段分组和旧类型转换行为保留。Step 6 起旧接口与新接口共用接收并发/内存、排队容量/内存/超时、全局/单源公平执行许可、执行预算、取消、数据源停用队列取消、配置快照和停机协议；旧入口仍返回数值 code，队列/接收拒绝保留 `Retry-After`。两个入口的拒绝、排队超时和取消均以 traceId 和原因记录，不记录 Token 明文或 SQL。
- Step 1 基线测试见 `backend/src/test/java/com/harrystation/ingest/LegacyInsertBaselineTests.java`；其中包括错误数值 code、415 媒体类型保留和 Retry-After 透传测试。

## 10. 冻结配置键

`system_config` 的键和默认值以 `V2__v11_foundation.sql` 初始化；实现代码通过 `ConfigKeys` 访问，不再散落字符串。关键值：

- `auth.registration.enabled=false`
- `auth.access-ttl-minutes=30`，`auth.refresh-ttl-days=7`
- `data.execution.max-concurrency=10`，`datasource.default-concurrency=5`
- `data.execution.queue-capacity=100`，`data.execution.queue-timeout-seconds=30`，`data.execution.queue-memory-mb=64`
- `data.intake.max-concurrent=20`，`data.intake.memory-mb=64`
- `data.execution.retry-after-seconds=1`，`data.execution-budget-seconds=15`
- `data.max-json-bytes=5242880`，`data.max-insert-rows=1000`
- `data.select.default-limit=100`，`data.select.max-limit=1000`
- `data.statement-timeout-seconds=10`，`data.shutdown-drain-seconds=30`
- `server.async-timeout-seconds=50`，`server.tomcat.threads.max=100`（部署属性，重启生效）
- `log.call.retention-days=30`，`log.audit.retention-days=90`，`cleanup.batch-size=1000`
- `cleanup.schedule='0 30 2 * * *'`（Step 7 的 V3 迁移新增；Spring cron，UTC，重启生效）
- `driver.upload.max-size-mb=50`，`storage.jdbc-dir=plugins/jdbc`
- 配置键集合见 `com.harrystation.ingest.config.ConfigKeys`。
- 硬上限/交叉校验：队列容量 0-1000、排队超时 1-120、执行预算 1-120、队列/接收内存 1-1024 MiB、接收并发 1-100、全局并发 1-100、单请求体最大 5 MiB、Retry-After 1-60、停机排空 1-300；`排队超时 + 执行预算 + 5 秒响应余量 <= HTTP 异步超时`；接收/排队内存不得小于单请求体上限；数据源 `maxConcurrency <= poolMax`。动态/重启生效规则见第 8 节。

## 11. 运行管理（Step 7 详细契约）

本节与 `docs/openapi.yaml` 同步，是管理页面联调前冻结的增补契约。旧数组接口继续保留用于兼容，新页面使用 SQL 分页接口。

### 11.1 设置中心

- `GET /api/admin/settings` 返回 `{version, items}`。`items` 只包含注册白名单中的安全设置；每项包含 key、value、defaultValue、effectiveValue、valueType、groupName、description、restartRequired、dynamic、pendingRestart、version、updatedBy、updatedAt。`metadata.cache-ttl-seconds` 不在设置中心展示（元数据缓存尚未接入）；密码、JWT secret、加密 key 等敏感键继续只由环境变量/部署密钥提供，含 `password`、`secret`、`credential`、`private-key`、`token`、`api-key` 等词的键不会展示或修改。
- `PUT /api/admin/settings` 接收 `{version, changes:[{key,value,version}]}`。`version` 是全局设置 generation；`changes[].version` 是行版本。两者都必须匹配当前值，否则返回 409 `VERSION_CONFLICT`。全局 generation 在 `admin_settings_state` 行锁内校验并递增，避免两个并发保存分别通过校验、却共同提交一个违反交叉约束的组合。
- 保存先校验白名单、类型、范围、重启前/重启后交叉约束，再在一个元数据库事务中写入所有行和成功审计。任何一项失败都不持久化；数据面停机排空时返回 503 `SERVICE_DRAINING`。
- 重启生效项保存后立即持久化，但当前进程继续使用旧值：响应和页面同时显示持久化值、当前生效值、默认值和 `pendingRestart`。重启前/重启后交叉约束同时校验旧重启值 + 新动态值和全部新值。`cleanup.schedule` 是重启生效的 Spring cron（6 段，UTC）。
- 设置保存成功审计与配置写入在同一个元数据事务中；审计写入失败会回滚配置写入。该语义只针对设置键；设置中心不保存业务凭据。

### 11.2 分页、调用日志与运行状态

- 所有分页接口统一 `page`（默认 1）、`pageSize`（默认 20，最大 100）、`sort`、`direction`，在 SQL 中执行 `COUNT(*)` 和 `LIMIT/OFFSET`，不得先全量查询再内存分页。`sort` 只允许固定白名单，未知值返回 400；`pageSize` 超过 100 被钳制为 100。时间过滤 `from` 含、`to` 不含，使用 ISO-8601。
- 新增 SQL 分页接口：`GET /api/admin/users/page`、`/jdbc-drivers/page`、`/datasources/page`、`/tokens/page`、`/api-keys/page`、`/logs/page`。原 `/api/admin/users`、`/jdbc-drivers`、`/datasources`、`/tokens`、`/api-keys`、`/logs` 数组接口保持兼容。
- `GET /api/admin/data-call-logs`、`/api/admin/audit-logs`、`/api/admin/cleanup-runs` 改为分页 envelope（`items,total,page,pageSize`）。数据调用日志过滤：from/to、dataSourceId、operation、status、requestId、traceId、tokenId；排序白名单 id、createdAt、durationMs、queueWaitMs、executionMs。旧日志过滤：from/to、apiKeyId、dataSourceId、status、requestId；排序白名单 id、createdAt、durationMs。审计过滤：from/to、actor、action、result、objectType、objectId；排序白名单 id、createdAt。清理记录过滤：from/to、taskCode、status；排序白名单 id、startedAt。
- 日志只返回安全字段，不返回请求/响应体、SQL、Token 明文、密码或堆栈。缺失字段在界面显示“未记录”，不虚构。数据调用状态包含 `SUCCESS`、`FAILED` 和 `UNCERTAIN`（目标结果不确定，区别于确定失败）。
- `GET /api/admin/runtime` 是运行状态主路径；`GET /api/admin/data-runtime` 保留兼容别名。快照包含持久化/当前生效配置、pendingRestart、draining、实例内全局/单源执行、队列数量/字节、接收并发/字节、retained 预算、按原因拒绝/超时/取消计数和连接池 active/idle/total/waiting/acquire timeout/lease/poolMax。运行指标是当前实例本地值，前端明确提示不是集群总量。
- 运行状态页每 5 秒轮询，离开页面即停止；前一次请求未完成时不会叠加新请求；失败时保留最后一次成功数据并显示错误和最后更新时间，不把旧数据表述为实时成功。

### 11.3 管理审计

- 审计使用请求级上下文。目标操作（设置、用户创建/修改、管理员重置密码、Token 创建/修改/轮换/撤销）在业务事务内写成功审计；若审计写入失败，业务回滚，且独立失败审计仍记录本次请求失败。数据源/驱动/清理等涉及外部副作用或非单一业务事务的操作，成功审计在请求完成后通过 pending fallback 写入；失败审计总在独立事务中写入，不随业务回滚。
- 动作使用语义名（如 `SETTINGS_UPDATE`、`USER_CREATE`、`PASSWORD_RESET`、`TOKEN_CREATE`），未单独建模的管理变更使用 method/path。审计包含操作者、动作、对象类型/ID、结果、安全摘要、来源 IP、traceId；请求体、查询串、密码、Token 明文、JWT、Cookie、凭据 URL、SQL 和异常文本不写入。密码只写“密码已修改”；Token 只写 ID/名称/前缀。
- `GET /api/admin/audit-logs` 分页查询。失败的审计写入会记录受控服务端日志，并尽量用独立事务保留失败事件；不得让一次非法认证请求产生高成本管理审计。认证失败沿用已有登录失败计数/锁定与限速逻辑，不写入 `admin_audit_log`。

### 11.4 日志保留清理

- 清理固定为四个元数据任务：`data_call_log`、`ingest_log`、`admin_audit_log`、`cleanup_run` 历史。调用日志保留 `log.call.retention-days`（默认 30，新/旧日志共用），审计保留 `log.audit.retention-days`（默认 90），清理记录自身保留 365 天；`cleanup.batch-size` 控制每批删除行数。只允许这四个元数据表，业务目标库不在清理范围。
- 每次开始固定 cutoff（run 开始时刻减保留期），不随执行时间漂移。每个任务有批次数和时间预算；预算耗尽时记录 `PARTIAL` 并停止追行。某批失败立即停止该任务，保留已完成删除计数，记录 `FAILED` 和安全错误类型；不得把部分完成标成 `SUCCESS`。定时/手动清理互斥，重叠触发返回 409 `CLEANUP_RUNNING`。
- 启动时按 `cleanup.schedule` 注册定时任务（默认 UTC 02:30），该项重启生效。`GET /api/admin/cleanup-runs` 分页查询历史；`POST /api/admin/cleanup-runs` 立即执行同一流程并返回四个任务结果，成功后写 `CLEANUP_RUN` 审计。页面提供确认后的立即清理。
- 首版互斥为单实例 `AtomicBoolean`，不提供跨实例分布式锁；多实例可能各自执行清理，按主键删除具备幂等性。清理记录历史本身也按 365 天清理。

## 12. Step 8 契约核验

- Step 8 没有新增业务接口，也不改变 V1.1 的请求/响应语义；它负责冻结契约证据和发布验收。
- `docs/openapi.yaml` 版本更新为 `0.8.0`，所有操作补齐唯一、稳定的 `operationId`，补齐认证公共端点安全定义、错误响应、tag 描述、license 信息和响应体 `oneOf` 判别字段。Redocly 校验通过且无剩余警告。
- 契约不是只做 YAML 解析：`Step8ContractTests` 通过真实 HTTP 栈核对 Cookie 属性、CSRF/Origin 拒绝、401/403 错误体、管理分页 envelope、旧数组接口、设置快照/版本/待重启语义、runtime 主路径与别名、分页上限；`DataSchedulingHttpTests` 等既有测试核对 429 与 `Retry-After`；真实 MySQL 的 `MySqlStep8IT` 核对管理登录/改密/刷新/退出、注册开关与 USER 权限、驱动上传、数据源测试、表列元数据、Token 创建/轮换/撤销、CRUD、跨表/跨 schema、InnoDB/MyISAM、旧 `/api/insert` 数值 code 与约束错误 400/409 以及调用日志。
- 旧 `/api/insert` 的数值错误码和 HTTP 400 约束错误保持兼容；新 `/api/v1/data` 的约束冲突为 409，不能把两套错误语义混用。
- OpenAPI 的 Cookie/CSRF/Retry-After 与真实接口一致性以自动化测试和浏览器验收为准；详细证据、命令、退出码和未验证项见 [docs/STEP8_ACCEPTANCE.md](STEP8_ACCEPTANCE.md)。


### 最终验收补充：密码边界

注册、创建用户、重置与自行改密：密码至少8个字符，UTF-8编码不超过72字节；超过限制返回400 VALIDATION_ERROR，不截断密码。超长登录凭据返回401。默认管理员只在新元数据库初始化，已有密码保持原值。

## V1.2.0 框架错误映射
框架404/405/406/413/415保持HTTP状态，参数缺失或类型错误为400；保留Allow等框架响应头，固定脱敏消息不回显路径/值。意外异常仍500。旧 /api/insert 的专用数值合同保持。
