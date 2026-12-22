# Step 7 后台与运行管理验收记录（详细返工版）

日期：2026-12-22

## 0. 历史与范围

- Step 6 review 修复已先收录于 `a891517 fix(step6): enforce drain units and expired queue checks`，未覆盖或改写该提交：
  - 停机等待使用 `TimeUnit.MILLISECONDS.toNanos` 统一换算；
  - 调度器在真正启动任务前再次检查排队截止时间；
  - 对应回归测试保留在全量测试中。
- Step 7 首版提交：`acef505`、`112ae6b`、`289f143`。本文件与本次详细返工一起提交，不重写上述历史。
- 范围：设置中心、运行时状态、新/旧调用日志、管理审计、保留清理、分页接口、管理页面、真实浏览器流程和真实 MySQL 验证。
- 未进入第 8 步；未实现应用、应用成员授权、用户自助生成 Token、endpoint 模板或元数据缓存；未推送、未部署。

## 1. 本次详细返工完成项

### 1.1 设置中心

- `GET /api/admin/settings` 返回 `{version, items}`；每项展示持久化值、默认值、当前生效值、动态/重启语义、`pendingRestart`、行版本、更新人和时间。敏感键不返回、不可改。
- `PUT /api/admin/settings` 接收顶层 `version` + `changes[{key,value,version}]`。全局该版本保存在 `admin_settings_state` 并加行锁递增，行版本逐项校验；任一版本冲突返回 409。
- 所有类型、范围、交叉约束在写入前整体校验；并发保存不会共同提交违反交叉约束的最终组合（已有并发回归测试）。
- 重启生效项保存后显示“持久化值 != 当前生效值”和“待重启”；重启前/重启后交叉约束同时校验。
- 设置白名单排除 `metadata.cache-ttl-seconds`（元数据缓存未接入）；`cleanup.schedule` 仍为重启生效。
- 设置成功审计与配置写入在同一个元数据事务中；审计写入失败会回滚配置写入。

### 1.2 审计与事务

- 新增请求级审计上下文。设置、用户创建/修改、管理员重置密码、Token 创建/修改/轮换/撤销在业务事务内写成功审计。
- 审计写入失败时业务回滚，拦截器通过独立事务写失败审计；已完成的业务回滚不会留下成功审计。
- 数据源、驱动、清理涉及外部副作用/多事务，成功审计在请求完成后通过 pending fallback 写入；失败审计不随业务回滚。这是“成功后尽量同事务”的明确边界。
- 安全摘要不包含密码、Token 明文、JWT、Cookie、凭据 URL、SQL、请求/响应体或异常栈；密码只写“已修改”，Token 只写 ID/名称/前缀。
- 认证失败沿用已有登录失败计数/锁定与限速，不写入 `admin_audit_log`，避免每个非法请求产生高成本管理审计。
- 审计查询改为 SQL 分页，支持时间、操作者、动作、结果、对象类型/对象 ID 过滤。

### 1.3 日志查询

- `data_call_log` 与旧 `ingest_log` 均支持 SQL 分页、时间边界、状态、requestId、Token/API Key、数据源等过滤；排序只允许白名单，未知排序返回 400。
- 新日志详情展示时间、requestId/traceId、Token、数据源、表、操作、状态、输入/返回/影响行、排队/执行/总耗时、事务模式、错误码、sqlState、vendorCode 和安全错误；缺失字段显示“未记录”。
- 目标结果不确定使用 `UNCERTAIN`，与确定失败 `FAILED` 区分。
- 旧数组接口 `/api/admin/logs` 保持兼容；新页面使用 `/api/admin/logs/page`。

### 1.4 清理

- 固定四个元数据任务：`data_call_log`、`ingest_log`、`admin_audit_log`、`cleanup_run` 历史。
- 调用日志保留 30 天（新/旧共用）、审计 90 天、清理记录自身 365 天；批大小 1000；每次 run 固定 cutoff，不随执行时间漂移。
- 每任务有批次数和时间预算；预算耗尽记 `PARTIAL`，批失败记 `FAILED` 并保留已完成计数，不允许把部分完成标为成功。
- 单实例 `AtomicBoolean` 防重入，手动/定时重叠返回 409；不提供分布式锁。
- 清理只允许四个元数据表；真实验证中包含独立业务 schema/表，清理后业务行保持不变。

### 1.5 运行状态与分页

- `GET /api/admin/runtime` 为主路径，`/api/admin/data-runtime` 保留兼容别名。
- 快照包含持久化/生效配置、`pendingRestart`、draining、实例内执行/接收/排队/retained 指标、按原因拒绝/超时/取消、单源执行上限和连接池 active/idle/total/waiting/acquire/lease/poolMax。
- 运行状态页每 5 秒轮询，离开即停止；前一次未结束时不会叠加；失败保留最后成功快照并显示错误和最后更新时间。
- 新增 `/users/page`、`/jdbc-drivers/page`、`/datasources/page`、`/tokens/page`、`/api-keys/page`、`/logs/page`；旧数组接口继续保留。所有分页在 SQL 中执行 `COUNT(*)` 与 `LIMIT/OFFSET`，默认 page=1/pageSize=20，最大 100。

### 1.6 管理页面与前端

- 页面覆盖：登录/注册/首次改密、用户、驱动（列表/上传/详情/引用数/启停/删除）、数据源（CRUD/KEEP-REPLACE/连接测试/表列浏览/写策略/连接池）、Token（CRUD/插件/允许表与操作/到期/启停/撤销/轮换/一次性明文）、输入能力、设置、运行状态、新旧调用日志、审计、清理记录。
- 数据源历史脱敏 JDBC URL 不写回；密码 KEEP/REPLACE 默认 KEEP；保存成功与“连接已验证”区分提示。
- Token 明文只在一次性对话框展示，关闭/离开清除；未写入 localStorage、URL 或日志。浏览器测试主动断言了存储和 URL。
- 保留既有 cookie 串行队列、session generation 和写请求不自动重放逻辑；session race 回归通过。

## 2. 实际验证

### 2.1 H2 全量后端测试

```powershell
cd backend
.\mvnw.cmd test
```

结果：

```text
Tests run: 185, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

Step 7 相关：

```text
Step7ManagementTests:                Tests run: 12, Failures: 0
Step7AuditTransactionTests:          Tests run: 1,  Failures: 0
Step7AuditRedactionTests:            Tests run: 2,  Failures: 0
RetentionCleanupServiceTests:        Tests run: 5,  Failures: 0
```

覆盖：设置默认/生效/待重启、全局版本 409、并发保存最终交叉约束、审计成功/失败/回滚、设置/用户/密码重置/数据源/Token/驱动审计脱敏、分页与时间边界、旧日志兼容、未认证/USER/首次未改密拒绝、清理批预算、部分失败、互斥、固定 cutoff、清理记录 365 天、拒绝任意表名。

### 2.2 真实 MySQL

使用隔离测试配置，脚本创建随机临时 schema，执行后删除；不读取/修改既有业务表，不提交凭据。

```powershell
.\scripts\verify-mysql-migration.ps1 -ConfigPath <隔离测试配置>
.\scripts\verify-step7-mysql.ps1   -ConfigPath <隔离测试配置>
.\scripts\verify-step4-mysql.ps1  -ConfigPath <隔离测试配置>
.\scripts\verify-step5-mysql.ps1  -ConfigPath <隔离测试配置>
.\scripts\verify-step6-mysql.ps1  -ConfigPath <隔离测试配置>
```

结果：

```text
MySQL migration verifier:
  empty_schema migrations=5 repeated_migrations=0
  upgrade_schema migrations=1+4 repeated_migrations=0 password_preserved=true
  V4 admin_settings_state seed and all six V5 indexes verified
  RESULT=PASS

MySqlStep7IT:                 Tests run: 3, Failures: 0, Errors: 0
  - MySQL LIMIT/OFFSET 分页与时间过滤
  - 清理四任务、30/90/365 天边界、业务 schema 不受影响
  - 设置成功/失败审计事务（含真实 MySQL 回滚与独立失败审计）

MySqlTableTransactionIT:      Tests run: 1, Failures: 0, Errors: 0
MySqlCrudIT:                  Tests run: 1, Failures: 0, Errors: 0
MySqlConcurrencyIT:           Tests run: 1, Failures: 0, Errors: 0
```

### 2.3 前端与真实浏览器

```powershell
cd frontend
pnpm build
# Successfully built; assets written to backend/src/main/resources/static
node --test --test-concurrency=1 tests/session-race.test.mjs
# 7 pass, 0 fail
```

真实 Edge 浏览器流程：

```powershell
.\scripts\verify-step7-browser.ps1 -Port 3318
# STEP7_BROWSER_OK
# BROWSER_RESULT=PASS
```

流程覆盖：首次登录/强制改密、登录会话刷新恢复、驱动上传/详情/启停/删除、数据源创建/测试连接/表列浏览/KEEP 编辑、Token 创建与一次性明文不落存储、Token 调用数据接口、撤销 Token、旧 API Key 与旧接口调用日志、设置非法值不显示成功、动态设置保存、重启项显示“待重启”、运行状态 5 秒轮询、无重叠请求、模拟失败与最后更新时间、离开页面停止轮询、新旧日志筛选与详情、“未记录”、审计详情、手动清理、用户创建、USER 首次改密后无法访问管理页面且 API 返回 403、最终退出。

截图位于 [`docs/step7-screenshots`](step7-screenshots/)，共 20 张；未截取原始 Token 明文。

### 2.4 API 契约与静态检查

- `docs/openapi.yaml` 已补充设置 snapshot/version、分页 envelope/参数、page 端点、runtime 主路径与别名、审计/清理分页、UNCERTAIN/PARTIAL/FAILED、驱动引用数、数据源 `jdbcUrlMasked` 等字段。
- `docs/API_CONTRACT.md` 第 11 节已同步。
- 使用 Redocly 校验：`docs/openapi.yaml` 有效。仍有 79 条 `operationId` 缺失警告（所有操作统一未设置 operationId 的既有风格，不影响解析、引用或契约字段）。
- `git diff --check` 通过；`mvnw -q -DskipTests package` 成功。

## 3. 已知边界

- 设置中心是安全配置界面，不是密钥管理界面；JWT/加密/主密钥继续来自环境变量或部署密钥。`metadata.cache-ttl-seconds` 不展示，因为元数据缓存未接入。
- 重启生效项不会热更新；页面明确展示持久化值与当前生效值。`cleanup.schedule` 仍需要重启。
- 管理审计只覆盖 `/api/admin/**` 的变更请求；认证失败不写入管理审计，沿用已有登录失败/锁定/限速。
- 设置、用户、密码重置和 Token 的成功审计与业务同事务；数据源、驱动、清理的成功审计在请求完成后写入。审计失败的事件会尽量独立保留，但不能替代外部副作用的补偿。
- 清理为单实例互斥；多实例可能各自执行，删除按主键幂等。首版没有分布式调度锁。
- 运行指标、清理调度为当前实例本地视图，不是集群聚合。
- 本次真实 MySQL 验证用于 Step 7 迁移/日志/清理/审计及 Step 4/5/6 回归；不进入第 8 步的综合故障与恢复验收。

## 4. 复验命令

```powershell
cd backend
.\mvnw.cmd test
.\mvnw.cmd -q -DskipTests package

cd ..
.\scripts\verify-mysql-migration.ps1 -ConfigPath <隔离测试配置>
.\scripts\verify-step7-mysql.ps1    -ConfigPath <隔离测试配置>
.\scripts\verify-step4-mysql.ps1   -ConfigPath <隔离测试配置>
.\scripts\verify-step5-mysql.ps1   -ConfigPath <隔离测试配置>
.\scripts\verify-step6-mysql.ps1   -ConfigPath <隔离测试配置>

cd frontend
pnpm build
node --test --test-concurrency=1 tests/session-race.test.mjs

cd ..
.\scripts\verify-step7-browser.ps1 -Port 3318
git diff --check
```
