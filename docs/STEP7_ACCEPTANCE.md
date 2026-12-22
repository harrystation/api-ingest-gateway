# Step 7 后台与运行管理交付记录

日期：2026-12-22

- Step 6 review 修复收录 commit：`a891517 fix(step6): enforce drain units and expired queue checks`
- Step 7 实现 commit：`acef505 feat(step7): complete admin runtime management`
- Step 7 重启前/重启后配置交叉约束加固 commit：`112ae6b fix(step7): validate restart-only cross constraints`
- 本交付记录随后续 docs commit 收录；未改写历史，未推送、未部署。

范围：在已有管理员认证、用户/Token、驱动、数据源、数据面调度和调用日志上，补齐设置中心、机器 Token 调用日志、管理审计、清理任务与记录、运行状态快照，以及用户/设置/运行状态/审计/清理页面。未进入第 8 步，不实现 endpoint 模板、元数据缓存、资源级权限或分布式清理调度锁。

## 1. 实现内容

### 1.1 设置中心

- 新增 `GET /api/admin/settings` 与 `PUT /api/admin/settings`，均要求 ADMIN access token。
- 设置页列出安全 `system_config` 行：key、value、valueType、groupName、description、restartRequired、version、updatedBy、updatedAt。敏感键（password/secret/credential/private-key/token/api-key 等词）不会展示或允许通过此接口修改；密码、JWT secret、加密 key 等继续只由环境变量/部署密钥提供。
- `PUT` 接收 `{changes:[{key,value,version}]}`；所有键必须存在、值类型正确、版本与当前行一致，所有范围和交叉约束先整体校验，再在一个事务中分组更新。任何一项失败都不写入；版本冲突返回 409 `VERSION_CONFLICT`；数据面停机排空期间返回 503 `SERVICE_DRAINING`。
- 数据面键复用 Step 6 的硬上限和交叉校验（排队/接收内存、请求体上限、排队超时、执行预算、HTTP 异步超时、全局/接收并发、语句超时、停机排空、重试间隔）；设置中心另校验认证 TTL/锁定、INSERT/select 限制、数据源默认并发/连接池、上传大小、元数据 TTL、日志保留天数、清理批大小、清理 cron 与驱动存储相对路径。
- 交叉规则：`data.select.default-limit <= data.select.max-limit`、`datasource.pool-min <= datasource.pool-max`、`datasource.default-concurrency <= datasource.pool-max`；`data` 相关约束继续包含“排队超时 + 执行预算 + 5 秒余量 <= HTTP 异步超时”和内存不得小于单请求体上限。
- 重启生效语义：queue capacity、queue/intake memory、HTTP async timeout、cleanup schedule 等保存后不改变当前进程的已启动组件，页面以 `restartRequired` 标记；全局并发、排队超时、执行预算、重试、接收并发、单请求体上限、语句超时和停机排空按 Step 6 语义读取。`cleanup.schedule` 会在启动时注册定时任务，重启生效。
- 加固配置生效语义：一次保存同时修改重启生效项和依赖它的动态项时，必须在**重启前**（旧重启项值 + 新动态值）和**重启后**（全部新值）两种状态下都满足交叉约束；否则返回 400 且不持久化，避免保存成功但重启前处于超时/内存交叉违规的窗口。
- 设置中心修改后调用数据面刷新；重启生效项由 `restartRequired` 明示。设置中心不保存或返回业务凭据。
- V3 迁移增加 `cleanup.schedule='0 30 2 * * *'`（STRING，restartRequired=true，UTC）。V3 仅新增一条 system_config 行，不修改既有业务表。

### 1.2 调用日志查询

- 新增 `GET /api/admin/data-call-logs`，支持 `limit`（默认 100、最大 500）、`requestId`、`traceId`、`tokenId`、`dataSourceId`、`operation`、`status` 过滤；按 id 倒序返回 `data_call_log` 安全字段，不返回请求/响应体、Token 明文或 SQL。
- 保留 `GET /api/admin/logs` 查询旧 `/api/insert` 的 `ingest_log`，兼容既有调用方。
- 前端“调用日志”页改为两个页签：机器 Token 数据 API 和旧 `/api/insert`；支持请求 ID、操作、状态过滤。
- 日志查询继续使用参数化过滤，不拼接用户输入的列/排序；默认/最大 limit 有界。

### 1.3 管理审计

- 新增 `AdminAuditInterceptor`，对 `/api/admin/**` 的 POST/PUT/PATCH/DELETE 请求在完成后写入 `admin_audit_log`：操作者、动作（method + path）、对象类型/对象 ID、HTTP 结果、脱敏摘要、来源 IP、traceId。
- 不记录请求体、查询串、Token、密码、完整 SQL 或堆栈；摘要只包含 method/path/HTTP 状态。
- 审计写入失败只记录服务端告警，不改变管理请求结果；审计记录在认证拦截器之后执行，行为完整的服务端写入不因审计失败回滚。
- 新增 `GET /api/admin/audit-logs`，支持 `limit`（最大 500）、`actor`、`action`（包含匹配）、`result`、`objectType`、`objectId` 过滤。
- 新增审计日志页面，展示时间、操作者、动作、对象、结果、来源 IP、traceId、摘要；不展示敏感请求内容。

### 1.4 分批保留清理

- 新增 `RetentionCleanupService`、`CleanupRunRepository`、`CleanupController` 和 `CleanupSchedulingConfig`。
- `log.call.retention-days` 同时控制 `data_call_log` 和旧 `ingest_log`；`log.audit.retention-days` 控制 `admin_audit_log`；`cleanup.batch-size` 控制每批删除行数。每批按 id 查询过期行后删除，清理不修改业务数据。
- 每次清理为每个任务写入 `cleanup_run`（任务码、开始/结束、删除行数、状态、安全错误类型）；任务失败记录 `FAILED` 和安全错误类名，服务端日志保留完整异常。清理任务并发时手动触发返回 409 `CLEANUP_RUNNING`。
- 启动时按 `cleanup.schedule`（默认 UTC 02:30，Spring cron）注册定时任务；值在启动时读取，重启生效。设置中心校验 cron 格式；启动时如果读到非法值，记录错误并回退到默认调度。
- 新增 `GET /api/admin/cleanup-runs` 历史查询与 `POST /api/admin/cleanup-runs` 立即清理；清理历史页面展示任务、开始/结束、删除行数、状态和安全错误信息，并提供立即清理入口。
- 清理只按保留期删除日志；`cleanup_run` 历史本身不自动删除。定时任务为每实例调度，不提供跨实例分布式锁；多实例可能各自执行清理，删除按主键和保留期幂等。

### 1.5 运行状态与用户页面

- 新增 `GET /api/admin/data-runtime`，返回 `DataRuntimeService.snapshot()`：配置快照、restartRequired、draining、Step 6 数据面指标、目标连接池 active/idle/total/waiting/acquire timeout/lease/poolMax。不返回凭据、Token 或 SQL。
- 新增运行状态页面，展示全局/接收/排队、内存、拒绝/超时/取消计数、配置生效语义、连接池和数据源活跃执行。
- 新增用户管理页面，复用已有用户 API：列表、创建、角色/启停、重置密码；不新增后端用户接口。

### 1.6 前端整合

- 侧边栏增加用户、设置、运行状态、审计日志、清理记录入口；路由和 API 客户端补齐对应请求。
- 设置页按 group 分页展示安全设置，布尔/数字/字符串编辑，显示重启标签、版本和最近修改；保存只发送变更项及版本，版本冲突自动重载。
- 调用日志页提供机器 Token 数据 API 与旧接口两个页签；审计/清理/运行状态页均为只读查询，清理页提供受确认的“立即清理”。
- 构建产物写入 `backend/src/main/resources/static`，与管理端源码一起提交。

## 2. 实际验证

### H2 全量测试

```powershell
cd backend
.\mvnw.cmd -q test
```

结果：

```text
Tests run: 173, Failures: 0, Errors: 0, Skipped: 0
```

新增 `Step7ManagementTests`（5 项）：

- 设置列表/安全行、版本化更新、审计写入和运行状态快照；
- 敏感键排除与拒绝、过期版本 409、非法交叉/数据 select 限制/清理 cron/存储路径/敏感键更新 400 且不写入；
- 重启前/重启后交叉约束：同时提高 HTTP 异步超时和执行预算时，重启前状态不满足约束则 400、不持久化；
- 数据调用日志过滤和字段展示；
- 清理分批删除、清理运行历史、立即清理接口；清理服务通过 `AtomicBoolean` 防重入（并发 409 路径未单独做自动化测试）。

原有 168 项后端测试及 Step 6 review 修复回归继续通过。

### 真实 MySQL

使用隔离测试配置，脚本创建随机临时 schema，执行后删除，不读取/修改既有业务表，不提交凭据：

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

Step 7 的 V3 迁移在这三个 MySQL 隔离 schema 上随 Flyway 正常应用；清理/设置中心业务未单独跑 MySQL 专用 IT，全部通过 H2 全量测试和打包应用 HTTP 冒烟验证。

### 前端

```powershell
cd frontend
pnpm build
# Successfully built; assets written to backend/src/main/resources/static
node --test --test-concurrency=1 tests/session-race.test.mjs
# 7 pass, 0 fail
```

管理端没有浏览器视觉自动化测试；以 Vite 生产构建、Session 回归测试和打包应用 HTTP 冒烟覆盖前后端联调路径。

### 打包应用 HTTP 冒烟

使用隔离 H2 内存元数据库启动打包 jar，验证：

```text
GET / -> 200，index.html 引用构建后的 assets/index-*.js
POST /api/auth/login -> 改密 -> 重新登录
GET /api/admin/settings -> 31 行安全设置
PUT /api/admin/settings -> 更新 auth.login.max-failures 成功并递增版本
GET /api/admin/data-runtime -> metrics/connectionPools 存在
GET /api/admin/audit-logs -> 记录 PUT /api/admin/settings，result=SUCCESS
GET /api/admin/cleanup-runs -> 200
GET /api/admin/users -> 200
GET /api/admin/data-call-logs -> 200
```

打包应用以 `--spring.datasource.url=jdbc:h2:mem:step7smoke...` 启动，未连接生产库；临时元数据库随进程结束消失。

### 打包与静态检查

```text
.\mvnw.cmd -q -DskipTests package
PACKAGE_EXIT=0

git diff --check
DIFF_CHECK_EXIT=0

SnakeYAML OpenAPI parse/reference check
YAML_OK
REFS=197 MISSING=0
```

## 3. 已知边界

- 设置中心是安全系统配置界面，不是密钥管理界面；敏感键不会返回或允许编辑。密码、JWT secret、加密 key 继续使用环境变量/部署密钥。
- 重启生效项保存后当前进程继续使用旧值；重启前/重启后交叉约束已在同一次保存中同时校验，但重启生效项不会热更新。`cleanup.schedule` 启动时读取，重启后生效。
- 管理审计覆盖 `/api/admin/**` 的变更请求，不覆盖 `/api/auth/login`、注册、改密等认证接口；它记录动作/对象/结果/来源 IP/traceId，不记录请求体或查询串。审计是同步 best-effort 写入，服务端写失败不会阻断管理请求。
- 清理为每实例定时任务，未实现分布式调度锁或跨实例“只执行一次”；多实例可能各自执行清理，按 id 和保留期删除具备幂等性。清理历史本身不自动清理。
- 清理按批删除，不保证跨批回滚；失败时记录安全错误类型和已完成进度，下一轮继续。完整异常只写入受控服务端日志。
- `metadata.cache-ttl-seconds` 在设置中心展示，但元数据缓存尚未接入；endpoint 模板 CRUD 仍未实现。
- 数据面运行指标、连接池快照和清理调度是进程内本地视图，不是集群聚合视图。
- Step 7 不进入第 8 步的锁等待/死锁/池耗尽/迁移恢复综合验收；本步真实 MySQL 记录用于确认既有 Step 4/5/6 路径和 V3 迁移未被破坏。

## 4. 复验命令

```powershell
cd backend
.\mvnw.cmd -q test
.\mvnw.cmd -q -DskipTests package

cd ..
.\scripts\verify-step4-mysql.ps1 -ConfigPath <隔离测试配置>
.\scripts\verify-step5-mysql.ps1 -ConfigPath <隔离测试配置>
.\scripts\verify-step6-mysql.ps1 -ConfigPath <隔离测试配置>

cd frontend
pnpm build
node --test --test-concurrency=1 tests/session-race.test.mjs

cd ..
git diff --check
```
