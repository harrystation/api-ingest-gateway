# Step 6 并发调度与生命周期控制交付记录

日期：2026-12-22

- 前序 Step 5 P1 修复 commit：`5d59c5e fix(step5): bound SELECT text and response serialization`
- Step 6 实现 commit：`f1a9977 feat(step6): unify data scheduling and lifecycle control`
- Step 6 连接池获取超时指标断言 commit：`ecf5de5 test(step6): assert connection acquire timeout counter`
- Step 6 review 修复见 [STEP6_REVIEW_FIXES.md](STEP6_REVIEW_FIXES.md)；review 修复收录 commit：`a891517 fix(step6): enforce drain units and expired queue checks`。
- 本交付记录随后续 docs commit 收录；未改写历史，未推送、未部署。

范围：在既有 `/api/v1/data`、`/api/insert`、认证、物理表授权、事务和异步取消实现上，补齐统一的接收准入、全局/单源公平调度、排队超时与内存预算、执行预算和取消、运行时配置发布、指标/日志、优雅停机及真实 MySQL 锁等待/取消/死锁验证。没有增加元数据缓存、应用级资源权限、JVM 表锁、自动重试或第 7 步后管页面。

## 1. 实现内容

### 1.1 统一数据面入口与调度

- `DataController`（`/api/v1/data`）和 `IngestController`（`/api/insert`）共用 `DataIntakeAdmission`、`DataBodyBudget`、`DataIntakeReader`、`DataExecutionPool` 和同一套任务提交/取消协议。
- 请求线程只做数据准入门、Token/API Key 认证、Content-Type 校验和有界原始请求体读取；JSON 解析、operation/table 校验、元数据解析、目标连接获取和 SQL 仍在工作线程完成。
- 管理 API 不进入数据执行池。数据任务满载时，管理 API 仍使用独立 MVC/元数据库路径。
- 全局执行并发默认 10、每数据源默认 5、等待队列 100、排队超时 30 秒、排队原始请求体预算 64 MiB、接收并发 20、接收内存 64 MiB、单请求体上限 5 MiB、Retry-After 1 秒、执行预算 15 秒、HTTP 异步超时 50 秒、停机排空 30 秒。

### 1.2 有界接收

- 接收并发按 `data.intake.max-concurrent` 动态读取；达到上限立即返回 429 `DATA_INTAKE_BUSY`，不阻塞等待。
- 接收内存按实际读取字节逐块计入 `DataBodyBudget`；预算不足返回 429 `DATA_INTAKE_MEMORY_LIMIT`。
- 单请求体超过 `data.max-json-bytes`（硬上限 5 MiB）返回 413。Content-Length 只用于提前拒绝，不作为最终计量依据；无 Content-Length 的分块/流式请求按实际读取字节继续受限。
- 接收阶段的原始请求体先计入 intake；入队时在预算锁内一次性转移到 retained，并同时成为任务所有权的一部分，不存在“先释放 intake 再占用 queue”的未计费窗口。
- retained 预算覆盖“已入队 + 正在执行”的原始请求体，直到工作线程完成/取消才释放；因此 `data.execution.queue-memory-mb` 在本实现中是保留原始请求体预算，而不是仅统计尚未被调度器取走的排队请求。该保守规则用于关闭调度交接窗口。
- 预算约束的是原始请求体实际字节，不包含 `ByteArrayOutputStream` 扩容容量、`toByteArray` 复制、解析后 JSON 对象图、字符串/集合分配和目标 JDBC 驱动内部缓冲。这些峰值仍可能高于预算，不能把该预算解释为整个 JVM 堆硬上限。
- 读取失败、客户端断开、413/429、Token/Content-Type 拒绝、排队取消和执行完成路径都通过同一幂等 `DataBodyReservation.release()` 和 intake permit 关闭逻辑释放，只释放一次。

### 1.3 全局/单源公平调度

- `DataExecutionPool` 使用独立的有界任务队列和有界 worker executor；全局许可、单源许可只在任务真正获得执行权时占用。连接等待、元数据查询、业务 SQL 和提交处理都属于执行阶段，不再另设等待连接的工作线程占位。
- 单源并发取 `min(dataSource.maxConcurrency, dataSource.poolMax)`；数据源服务同时要求 `maxConcurrency <= poolMax`。调度器另外做兜底钳制，避免直接写库的非法记录突破 Hikari 上限。
- 每个数据源使用独立 FIFO 队列；调度器通过 ready-source 轮转每次最多从每个源取一个任务，避免持续繁忙的数据源饿死其他源。不提供全局严格 FIFO。
- 饱和数据源的任务留在自己队列，不占用工作线程等待单源许可；不同数据源仍可执行。
- 等待队列任务数受 `data.execution.queue-capacity` 硬限制；容量 0 表示不排队：有空闲全局/单源许可时立即执行，否则返回 429 `DATA_QUEUE_FULL`。队列满返回 429 `DATA_QUEUE_FULL`；请求体内存不足返回 429 `DATA_QUEUE_MEMORY_LIMIT`；均附 `Retry-After`。
- 不使用无界二级任务队列、无限等待或 CallerRunsPolicy。worker executor 使用 `SynchronousQueue`，取消 executor 使用 2 线程 + 64 容量有界队列；计时器只承载受队列容量和全局执行上限约束的队列/执行期限任务。

### 1.4 排队超时与任务状态

- 排队期限从成功入队时的单调时钟快照计算；排队超时修改不追溯已有任务。到期由计时器主动移除并释放 retained/队列计数，不等到轮到时才检查。
- 超时返回 429 `DATA_QUEUE_TIMEOUT` 和 `Retry-After`；被移除任务不会在后续执行槽释放后写入。
- 排队取消、HTTP 超时/断开、停机、源停用、任务启动和 worker 完成通过调度器锁、任务状态、`QueuedRequestGuard` 和幂等 reservation 协调；同一任务最多执行一次、完成一次、释放一次。
- 第 4 步的“HTTP 结束后未开始任务不得执行”保护保留；工作线程启动时重新读取 Token、数据源状态、允许表和操作。排队任务不持有目标 JDBC 连接。
- 工作线程实际开始后，执行许可一直保持到该任务真实返回并完成连接、语句、锁和 reservation 清理；HTTP 响应结束/超时不是提前归还许可的依据。

### 1.5 执行预算与取消

- `data.execution-budget-seconds` 在 worker 真正开始执行时快照；预算覆盖连接获取、元数据、业务 SQL 和提交处理，不包含排队时间。
- 可注册的 JDBC Statement 设置 `setQueryTimeout` 时会按执行剩余预算向下收紧；元数据/提交阶段由执行期限计时器和连接清理兜底。
- 每个执行拥有 `DataExecutionControl`，通过线程本地上下文注册 Statement 和 Connection；执行预算到期、HTTP 异步超时、客户端断开（尚未开始或运行中）时尽力触发取消。
- Statement.cancel/Connection.abort 不在调度锁、计时线程或 Tomcat 线程上执行，而是提交到有界取消 executor。常规 HTTP/执行预算到期只取消 Statement 并等待 worker 真正结束；只有停机排空超时才额外尽力 abort 连接。
- `cancel` 返回、线程中断或 HTTP 超时都不等于事务回滚成功；worker 结束前执行许可不释放。取消与 commit 存在竞态：超时可能发生在提交前、提交中或提交完成后，响应和 `data_call_log` 会记录超时/失败，但不能承诺所有超时写都未生效。
- 保留 Step 4/5 的提交不确定、回滚失败淘汰连接和 `TARGET_RESULT_UNCERTAIN` 处理；禁止自动重试写操作。

### 1.6 配置快照与发布

- `DataSchedulingSettings` 固定启动快照：`data.execution.queue-capacity`、`data.execution.queue-memory-mb`、`data.intake.memory-mb`、`server.async-timeout-seconds`。这些值持久化后需重启生效。
- 动态/新事件读取：`data.execution.max-concurrency`、`data.execution.queue-timeout-seconds`（入队快照）、`data.execution-budget-seconds`（执行开始快照）、`data.execution.retry-after-seconds`、`data.intake.max-concurrent`、`data.statement-timeout-seconds`、`data.max-json-bytes`；`data.shutdown-drain-seconds` 在停机开始时读取。
- 数据源 `maxConcurrency` 由数据源更新流程更新；降低不终止在途事务，新任务等待自然回落；提高会在数据源回调后调度排队任务。连接池更换继续遵守既有 retired-pool drain 规则。
- `DataRuntimeService` 提供内部配置发布和状态快照。更新先按硬范围、执行预算与 HTTP 总预算的交叉约束、内存与单请求体上限的交叉约束校验，再持久化到 `system_config`；非动态项在返回的 `restartRequired` 中明确标记。数据面进入 drain 后拒绝配置更新。
- 本步没有新增公开的 ADMIN HTTP 配置/状态接口；`DataRuntimeService` 作为内部发布/快照服务供测试和第 7 步页面调用。Tomcat `server.tomcat.threads.max` 是重启生效的部署属性（默认 100，可用 `SERVER_TOMCAT_MAX_THREADS` 覆盖），不动态改系统配置。
- 队列容量、队列内存、接收内存和 HTTP 异步超时不强行动态缩容；避免出现缩小后不确定的在途预算。

### 1.7 优雅停机

- `DataPlaneLifecycle` 是 `SmartLifecycle`，phase 为 `SmartLifecycle.DEFAULT_PHASE - 512`，高于 Spring Boot web-server graceful-shutdown 的 `DEFAULT_PHASE - 1024`，因此停机时先停数据面、后停 Web 服务器。
- 它实现 `isPauseable() == false`：Spring 7 测试/上下文缓存暂停不会拆掉数据面的目标池、驱动加载器或调度线程。
- 顺序：停止数据准入 → 取消尚未开始的排队任务并返回 503 `SERVICE_DRAINING` → 等待已开始任务在排空预算内结束 → 超过期限时设置不确定错误、尽力取消/终止并记录仍有在途 → 关闭目标连接池 → 关闭驱动 classloader → 关闭 worker/timer/cancel 线程。
- 排空结束后额外等待 2 秒清理窗口；届时仍未结束的任务以 `ERROR` 记录，不虚报“全部排空”。队列中的 `DeferredResult` 会被 503 完成，不永久悬挂。
- `application.properties` 启用 `server.shutdown=graceful`、`spring.lifecycle.timeout-per-shutdown-phase=${APP_SHUTDOWN_TIMEOUT:305s}` 和 `server.tomcat.threads.max=${SERVER_TOMCAT_MAX_THREADS:100}`。容器终止宽限期必须大于实际 `data.shutdown-drain-seconds` + 2 秒清理余量；默认 30 秒排空建议至少 60 秒宽限期。若将排空调到更高值，必须同步提高容器宽限期和 `APP_SHUTDOWN_TIMEOUT`。
- 停机阶段配置更新接口拒绝修改，但管理状态读取仍可响应。

### 1.8 指标与日志

- `DataPlaneMetrics` 提供：全局/单源执行数、排队任务数和原始字节数、接收并发和字节数、执行/排队耗时累计、接收/排队/执行拒绝、排队超时、源/停机队列取消、执行超时、取消计数、停机剩余队列/在途。
- `DataRuntimeService.snapshot()` 聚合配置、restart-required 标记、数据面指标和 `DataSourceRegistry.PoolMetrics`（连接池 active/idle/total/waiting、acquire timeout、lease、pool max）。指标标签和快照不使用 requestId、Token 明文、SQL 或表名。
- 调度器/执行控制记录带 traceId 的拒绝、队列超时、源/停机取消、执行预算到期和取消原因；新旧入口的同步拒绝通过各自异常处理器记录并保持新字符串 code/旧数值 code。
- 指标/状态当前为进程内快照，不引入持久化请求状态机、外部指标系统或额外中间件。

### 1.9 两实例边界

- 全局/单源并发、队列和内存预算都是**每个进程实例**的本地限制，不声称集群全局并发限制。
- 多实例同行/同表正确性仍由数据库事务、唯一约束、行锁、条件更新和业务键负责；不增加 JVM 表锁，也不提供跨实例自动重试。
- 缓存（元数据）和第 7 步完整后管页面/审计/清理不在本步范围内。

## 2. 实际验证

### H2 全量测试

```powershell
cd backend
.\mvnw.cmd -q test
```

结果：

```text
Tests run: 168, Failures: 0, Errors: 0, Skipped: 0
```

其中 2 项为 Step 6 review 修复回归（停机排空毫秒/纳秒换算、计时回调延迟时启动前再次检查排队期限）；实现时首轮为 166 项。

新增/扩展覆盖包括：

- `DataExecutionPoolTests`：全局/单源许可、单源饱和不阻塞其他源、同源并发不添加 JVM 表锁、单源钳制到 Hikari max、队列容量 0、队列满、队列内存、排队超时、执行预算超时、HTTP 取消、源停用、停机取消/排空/超时、全局和单源并发提高/降低、排队期限快照。
- `DataSchedulingHttpTests`：用小型测试配置（队列容量 1）走完整 HTTP 路径验证队列满 429 + Retry-After。
- `DataQueueTests`：接收并发满、接收内存满、队列内存满、HTTP 排队超时（新旧入口）、旧入口数值 code、连接池耗尽时保持执行许可、管理 API 满载仍响应、数据源停用取消排队任务、停机 503 双格式、旧 Token/API Key 重查、异步取消/防重复执行。
- `DataIntakeReaderTests`：无 Content-Length 分块读取、实际字节超限 413、读取失败、预算不足 429、释放一次。
- `DataIntakeAdmissionTests` / `DataBodyBudgetTests`：接收并发动态上限、输入/保留预算原子转移、不可转移时不扣减、重复 release 幂等。
- `DataRuntimeServiceTests`：默认值、动态全局并发生效、重启生效队列容量持久化但不改当前调度器、非法交叉配置、内存低于单请求体、drain 时拒绝配置、快照字段。
- `DataPlaneLifecycleTests`：SmartLifecycle 高 phase、不可暂停、停机顺序验证。
- 既有 Step 1-5 测试、Step 4 事务/取消测试和 Step 5 CRUD/响应限制测试继续通过。

### 真实 MySQL

使用隔离测试配置；脚本只创建随机临时 schema，验证后删除，不读取/修改既有业务表，不提交凭据：

```powershell
.\scripts\verify-step4-mysql.ps1 -ConfigPath <隔离测试配置>
.\scripts\verify-step5-mysql.ps1 -ConfigPath <隔离测试配置>
.\scripts\verify-step6-mysql.ps1 -ConfigPath <隔离测试配置>
```

结果：

```text
MySqlTableTransactionIT: Tests run: 1, Failures: 0, Errors: 0, Skipped: 0
MySqlCrudIT:             Tests run: 1, Failures: 0, Errors: 0, Skipped: 0
MySqlConcurrencyIT:      Tests run: 1, Failures: 0, Errors: 0, Skipped: 0
```

- `MySqlConcurrencyIT` 走完整控制器的行锁等待 UPDATE，在 1 秒执行预算到期后取消正在等待的 MySQL Statement，返回 504 `TARGET_TIMEOUT`，确认执行许可在 worker 真正结束后释放、行值未被网关更新。
- 同一真实 MySQL 实例通过 `DataWriteTransaction` 两连接反向更新制造 InnoDB 死锁，验证一侧得到 `TARGET_DEADLOCK`、另一侧提交；该用例验证的是网关事务层而非完整 HTTP 数据面，已如实区分。
- MySQL 锁等待取消场景验证了当前 MySQL Connector/J（26.10.0）下 Statement.cancel/超时能让等待中的 UPDATE 结束；未把这一结果外推到所有 JDBC 驱动。
- 临时 schema 前缀：Step 4 `gateway_tx_review_*`、Step 5 `gateway_crud_review_*`、Step 6 `gateway_concurrency_review_*`；脚本执行后删除。
- Step 6 review 修复本轮未独立重跑 MySQL IT；上表为实施期间的真实 MySQL 记录，review 修复说明见 [STEP6_REVIEW_FIXES.md](STEP6_REVIEW_FIXES.md)。

### 打包与静态检查

```text
.\mvnw.cmd -q -DskipTests package
PACKAGE_EXIT=0

git diff --check
DIFF_CHECK_EXIT=0

SnakeYAML OpenAPI parse/reference check
YAML_OK
REFS=170 MISSING=0
```

## 3. 已知边界

- 接收/排队预算是原始请求体实际字节预算，不覆盖 JVM 序列化缓冲、复制和解析对象图；目标 JDBC 驱动仍可能按自身 fetch/buffer 预取，应用预算不能保证驱动内部峰值内存。
- 取消是尽力而为：`Statement.cancel` 和停机超时的 `Connection.abort` 由有界 executor 执行；驱动不响应时执行许可仍被占用，不伪造空闲槽位。取消/超时不等于回滚成功，commit 竞态仍可能产生不确定结果。
- 停机排空超时可能留下仍在运行的驱动任务；实现记录剩余数量并继续清理，不承诺强制关闭等于成功回滚。容器宽限期必须大于实际排空预算及清理余量。
- 本步没有新增公开 ADMIN 配置/状态 HTTP 接口；内部 `DataRuntimeService` 已提供持久化/快照，供第 7 步接入页面。第 7 步完整后管页面、审计、缓存和清理仍未实现。
- 全局/单源并发是每实例限制；不提供集群全局治理、跨实例幂等或自动重试。
- 管理 API 不进入数据执行池，但与数据面共享 Tomcat、元数据库、CPU 和网络资源；不等价于物理资源完全隔离。

## 4. 复验命令

```powershell
cd backend
.\mvnw.cmd -q test
.\mvnw.cmd -q -DskipTests package

cd ..
.\scripts\verify-step4-mysql.ps1 -ConfigPath <隔离测试配置>
.\scripts\verify-step5-mysql.ps1 -ConfigPath <隔离测试配置>
.\scripts\verify-step6-mysql.ps1 -ConfigPath <隔离测试配置>
git diff --check
```
