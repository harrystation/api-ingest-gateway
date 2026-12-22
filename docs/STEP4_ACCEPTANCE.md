# Step 4 JSON + INSERT 最小链路交付记录

日期：2026-12-22
范围：输入插件解析、`POST /api/v1/data` 的 JSON + INSERT 最小链路、工作线程执行、真实物理表解析/授权、严格字段和类型校验、参数化 INSERT、事务策略、调用日志，以及旧 `/api/insert` 适配。

代码目录：

- `backend/src/main/java/com/harrystation/ingest/data/`：新数据执行链、执行池、物理表解析、严格校验/绑定、事务与调用日志。
- `backend/src/main/java/com/harrystation/ingest/ingest/`：旧 `/api/insert` 异步控制器、兼容处理器和旧行写入器。
- `backend/src/main/java/com/harrystation/ingest/input/`：输入插件 SPI 与 JSON 插件解析。
- `backend/src/main/java/com/harrystation/ingest/token/`、`apikey/`：排队后认证/配置复查辅助方法。
- `backend/src/test/java/com/harrystation/ingest/data/`、`LegacyInsertBaselineTests.java`：第 4 步测试。
- `docs/openapi.yaml`、`docs/API_CONTRACT.md`、`docs/IMPLEMENTATION_PLAN.md`、`README.md`：接口和进度文档。

## 1. 完成内容

### 输入插件与请求准入

- `InputPlugin` 增加 `parse(byte[])`；`JsonInputPlugin` 复用既有 `DataRequestJsonParser` 的严格字节解析器，没有改用 Spring Boot 默认的宽松 `ObjectMapper`。
- `POST /api/v1/data` 使用机器 Token `Authorization: Bearer`；准入阶段检查 Token/插件、Content-Type 和请求体字节上限，不执行 SQL。
- 原始请求体按实际读取字节计量，超过 `data.max-json-bytes` 返回 413；Content-Length 超出上限时在读取前拒绝。
- 请求线程只完成准入和原始请求体读取；JSON 解析、表/列元数据校验、SQL 生成和事务执行都在数据工作线程。
- 新接口和旧 `/api/insert` 共用 `DataExecutionPool` 和 `DeferredResult`。Step 4 的执行池由 `data.execution.max-concurrency`（默认 10）和 `data.execution.queue-capacity`（默认 100）界定；abort 策略下队列满立即返回 429 `DATA_QUEUE_FULL` 和 `Retry-After`。
- 排队期间不获取目标 JDBC 连接；工作线程在获准执行后才取连接。

### 真实物理表授权

- 新增 `PhysicalTableResolver`：按请求的 catalog/schema/table 和 Token 的允许表结构身份，在目标数据库真实 JDBC 元数据中定位对象。
- 省略 catalog/schema 时使用当前目标连接默认值；大小写规则取自 `DatabaseMetaData` 的 `storesUpperCaseIdentifiers` / `storesLowerCaseIdentifiers`，不统一转小写。
- 先解析请求表和所有允许表到同一真实物理对象（catalog/schema/table），核对对象相同后才允许执行；不把同名表在其他 schema 中自动扩展为授权表。
- SQL 只使用解析后的真实标识符和数据库元数据返回的引用符；没有有效引用符且标识符不符合严格简单标识符规则时，返回 422 `IDENTIFIER_UNSUPPORTED`，不拼接客户端路径。
- 重复或歧义表对象返回 400；新接口对未授权/未找到表返回 403，旧接口保留未找到表返回 400 的兼容行为。
- 排队后的工作线程重新读取 Token 当前状态：撤销/过期/停用返回 401；允许表/操作变化按当前配置重新核对；数据源或输入插件绑定变化返回 409 `TOKEN_CONFIG_CHANGED`，不沿用旧绑定。
- 旧 `/api/insert` 同样进入物理表解析、允许表核对、元数据列读取和事务执行；Legacy API Key 在排队后复查当前启用状态和允许表，并在数据源绑定提前捕获后不再执行旧绑定。

### INSERT 校验与执行

- 请求只接受 `INSERT`；`SELECT`/`UPDATE`/`DELETE` 在 Step 4 返回 422 `CAPABILITY_UNSUPPORTED`，没有提前实现 Step 5。
- 首版 INSERT 规则：`rows` 非空且不超过 `data.max-insert-rows`（默认 1000）；所有行首版必须使用相同字段集合；省略列使用数据库默认值；显式 `null` 与省略区分。
- 未知列、生成列、自增列、按真实列解析后重复的列、缺少非空且无默认值的列返回 400；同批字段集合变化返回 400。
- 拒绝包含 `columns`、`values`、`where`、`limit` 的 INSERT 请求。
- 类型按目标真实 JDBC 类型转换并检查整数范围、DECIMAL 精度/scale、布尔值、日期时间及时区；大整数和 DECIMAL 支持字符串输入；二进制/LOB/复杂类型返回 422 `TYPE_UNSUPPORTED`。
- 写入使用 PreparedStatement 占位绑定；表名、列名只来自元数据解析结果，不执行客户端提供的 SQL 片段。
- 支持单行和多行批量 INSERT；批量结果含 `SUCCESS_NO_INFO` 时不伪造计数，返回 `affectedRows=null`、`affectedRowsReliable=false`。
- 每次执行写入 `data_call_log`：trace/request、Token、数据源、插件、表、操作、状态、输入/影响行数、可靠性、事务标记、等待/执行/总耗时、SQLState/vendor、错误码和安全消息。日志失败不影响业务结果。

### 事务策略

- 数据源 `REQUIRE_TRANSACTION`（默认）在目标驱动声明不支持事务时返回 422 `TRANSACTION_UNSUPPORTED`。
- 事务模式使用目标数据库本地事务；执行失败 rollback；commit 失败返回 503 `TARGET_RESULT_UNCERTAIN`，不把未知提交结果包装成普通目标错误。
- `ALLOW_NON_TRANSACTIONAL` 只允许单行 INSERT；多行 INSERT 在执行前返回 422 `ATOMIC_BATCH_UNSUPPORTED`；成功响应和日志标记 `transactional:false`。
- 事务策略继续由管理员显式配置；`supportsTransactions` 之外的表引擎事务保证仍由管理员确认，符合契约限制。

### 旧接口适配

- `/api/insert` 响应结构、`X-API-Key`、`insert_data` 对象/数组、数值错误 code 和 `Retry-After` 保留；成功响应变为 `DeferredResult` 异步完成。
- 旧接口保留原有 `JdbcInsertWriter.parseRows` 的字段分组、宽松类型转换、未知列 400、每次最多 1000 行等兼容行为；新增字段集混合用例回归测试。
- 旧接口也使用共享物理表解析、事务策略、有界执行池和响应线程释放；Content-Type 检查仍在 API Key 认证前完成，以保留 415 数值错误行为。
- 旧接口错误仍由 `LegacyIngestExceptionHandler` / 数值 DTO 返回，没有切换到新接口的字符串错误结构。

### 接口与文档

- `docs/openapi.yaml` 更新为 Step 4 状态：`/api/v1/data` 标记 `implemented-insert-only`，补充 `ApiInsertResponse`、`InsertResult`、409/413/415/422/429/502/503/504 响应和 Token 排队重查说明。
- 更新 `docs/API_CONTRACT.md`、`docs/IMPLEMENTATION_PLAN.md`、`README.md`。
- 本步未新增数据库迁移；V1/V2 结构未修改。

## 2. 测试与验证

### 后端全量测试

```powershell
cd backend
.\mvnw.cmd -q test
```

实际执行结果：

```text
TOTAL tests=85 failures=0 errors=0 skipped=0
```

新增/调整测试覆盖：

- `DataApiTests`：机器 Token 单/多行 INSERT、真实元数据解析、跨 schema 物理授权、字段/必填/生成列/未知列校验、事务回滚、非事务策略、Token 作用域、严格解析、撤销/Content-Type/认证、`requestId` 校验、`data_call_log`。
- `DataQueueTests`：排队后 Token 撤销和数据源绑定变化重查、队列满 429 与 `Retry-After`、排队超时取消、受管连接 abort/驱逐。
- `DataExecutionPoolTests`：有界队列容量拒绝。
- `DataIntakeReaderTests`：请求体字节上限及 Content-Length 早拒绝。
- `DataWriteTransactionTests`：提交结果不确定、回滚失败后不恢复自动提交并 abort、约束错误回滚、非事务多行拒绝。
- `InsertSqlWriterTests`：批量 `SUCCESS_NO_INFO` 不伪造计数、已知计数求和。
- `QueuedRequestGuardTests`、`TableTransactionSupportTests`：取消/完成与任务启动的原子竞争、MySQL 引擎判定。
- `LegacyInsertBaselineTests`：异步旧接口成功、混合字段集、缺少 API Key 的错误数值、415 兼容和目标约束 400 兼容。
- 既有 Step 1/2/3 测试继续通过，包括严格 DTO 解析、驱动/数据源生命周期、认证/Token/并发撤销测试。

### OpenAPI 检查

使用 SnakeYAML 解析 `docs/openapi.yaml` 并遍历所有内部 `$ref`：

```text
YAML_OK
REFS=162 MISSING=0
```

### 真实 MySQL 事务引擎验证（review 补验）

使用隔离的 FineReport/RPA MySQL 测试库执行 opt-in IT（随机 `gateway_tx_review_*` 临时 schema，执行后删除，不读取或修改既有业务表）：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-step4-mysql.ps1 `
  -ConfigPath <隔离测试库JSON>
```

结果：

```text
Tests run: 1, Failures: 0, Errors: 0, Skipped: 0
```

覆盖真实 MySQL InnoDB 重复键事务全回滚、MyISAM 在 `REQUIRE_TRANSACTION` 下拒绝、显式非事务单行成功、非事务多行拒绝。首次执行暴露的是测试准备阶段复用 `setCatalog` 前 Statement 的问题，已修正测试；不涉及生产 SQL 路径。

### 未在本步重复执行的验证

- 本步未新增或修改 Flyway 迁移；真实 MySQL 迁移/启动验证沿用 Step 2/3 记录，未重复执行临时 schema 验证。
- 常规自动化测试的目标库仍使用 H2 MySQL 模式；真实 MySQL 的完整 HTTP 数据路径、SQL 方言差异、连接池故障和故障注入验收留在 Step 8。真实 MySQL 事务引擎策略已由上述 opt-in IT 补验。

## 3. 已知限制 / 后续步骤

- `POST /api/v1/data` 当前只实现 JSON + INSERT；完整 CRUD 在 Step 5。
- 执行池当前只做任务数容量拒绝；排队超时、取消、单源并发限制、接收/排队内存预算、动态调整和优雅停机在 Step 6。
- Review 修复已增加 HTTP 异步超时、错误和完成回调；未开始任务可原子取消并移出队列。已开始任务的取消/数据库终止以及独立排队期限仍在 Step 6 完善。
- 元数据当前每次请求实时读取目标 JDBC 元数据，未接入 60 秒缓存；Step 6/7 再补缓存失效和变更处理。
- 严格类型矩阵首版只覆盖 JSON/基础关系类型；二进制、LOB、复杂类型返回 422，后续按实际需求扩展。
- 旧接口的旧类型转换和字段分组行为优先保留；目标约束错误保留旧 400/数值 code；新接口仍使用 409。新引入的队列 429、超时和不确定结果单独返回，不伪装旧错误。
- 管理端尚未提供 Step 4 数据执行页面或调用日志查询页面；第 7 步补齐。
- 本步未推送远程仓库、未部署。
