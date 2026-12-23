# API 数据网关

A controlled JDBC gateway for authenticated API calls and structured JSON CRUD, independent of any AI platform.

> 正在按 V1.1 蓝图分步重构。第 1-6 步已完成 review 及 review 修复；第 7 步已完成 review 并收录 review 修复；第 8 步集成、故障、性能与发布验收已完成，等待 review。**V1 默认推荐单实例部署。**

第 7 步 review 修复见 [docs/STEP7_REVIEW_FIXES.md](docs/STEP7_REVIEW_FIXES.md)；第 8 步验收见 [docs/STEP8_ACCEPTANCE.md](docs/STEP8_ACCEPTANCE.md)，性能结果见 [docs/PERFORMANCE_REPORT.md](docs/PERFORMANCE_REPORT.md)，部署见 [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md)，备份恢复见 [docs/BACKUP_RESTORE.md](docs/BACKUP_RESTORE.md)，发布检查见 [docs/RELEASE_CHECKLIST.md](docs/RELEASE_CHECKLIST.md)。

实施基线（V1.1，含 token 绑定输入插件、工作线程解析、两层并发和非事务写入策略）见 [docs/ARCHITECTURE_BLUEPRINT.md](docs/ARCHITECTURE_BLUEPRINT.md)；8 步实施节奏见 [docs/IMPLEMENTATION_PLAN.md](docs/IMPLEMENTATION_PLAN.md)；第 1 步冻结接口见 [docs/API_CONTRACT.md](docs/API_CONTRACT.md)；管理员认证与 Token 接口见 [docs/openapi.yaml](docs/openapi.yaml)；第 2 步驱动/数据源管理接口见 [docs/DRIVER_DATASOURCE_API.md](docs/DRIVER_DATASOURCE_API.md)；真实 MySQL 迁移验证记录见 [docs/MYSQL_MIGRATION_VERIFICATION.md](docs/MYSQL_MIGRATION_VERIFICATION.md)，可重复执行脚本为 [scripts/verify-mysql-migration.ps1](scripts/verify-mysql-migration.ps1)；第 4 步交付记录见 [docs/STEP4_ACCEPTANCE.md](docs/STEP4_ACCEPTANCE.md)，review 修复见 [docs/STEP4_REVIEW_FIXES.md](docs/STEP4_REVIEW_FIXES.md)，第 5 步交付记录见 [docs/STEP5_ACCEPTANCE.md](docs/STEP5_ACCEPTANCE.md)，第 6 步交付记录见 [docs/STEP6_ACCEPTANCE.md](docs/STEP6_ACCEPTANCE.md)，第 6 步 review 修复见 [docs/STEP6_REVIEW_FIXES.md](docs/STEP6_REVIEW_FIXES.md)，第 7 步交付记录见 [docs/STEP7_ACCEPTANCE.md](docs/STEP7_ACCEPTANCE.md)。

AI 平台前置节点负责字段映射、取值和格式化；本服务不做字段映射，只负责校验、转换和参数化 SQL。

## 当前功能

- 管理端 JWT access token + HttpOnly refresh cookie 会话；首次登录强制改密；登录失败锁定
- 注册开关、管理员用户管理、改密/重置密码/停用后的会话失效
- JDBC 驱动上传/管理；数据源 CRUD、连接测试、真实表列元数据
- 机器 Token 管理：数据源/输入插件/允许表/允许操作绑定，创建/编辑/撤销/轮换
- 机器 Token 数据 API：`POST /api/v1/data` 的 JSON + INSERT/SELECT/UPDATE/DELETE；统一有界接收/排队/公平执行调度、执行预算与取消、`DeferredResult`；真实物理表授权；事务策略与 `data_call_log`
- 旧 API Key 管理和 `POST /api/insert` 兼容（共享接收/排队/调度、授权、元数据解析、执行预算、取消和事务策略）
- 数据面配置快照、运行状态/指标接口；优雅停机和有界排队；真实 MySQL 锁等待/取消/死锁验证
- 设置中心：版本化原子更新、硬上限/交叉校验、重启前/重启后语义校验、敏感键排除、操作审计
- 机器 Token 数据调用日志、旧 INSERT 调用日志、管理审计日志、分批保留清理与清理记录
- Vue 3 管理端：登录、注册、首次改密、数据源、驱动、访问 Token（创建/轮换/撤销及一次性明文）、旧 API Key、调用日志、用户、设置、运行状态、审计、清理记录
- Step 8 验收：真实 MySQL HTTP 端到端、真实 Edge 浏览器、故障/并发/停机/备份恢复证据；没有新增业务接口。V1 不实现应用/成员授权、自助 Token、endpoint 模板或元数据缓存

## 写入接口

### 机器 Token：`POST /api/v1/data`（第 5 步 CRUD + 第 6 步统一调度）

```http
POST /api/v1/data
Authorization: Bearer <machine-token>
Content-Type: application/json

{
  "requestId": "run-20261222-0001",
  "operation": "INSERT",
  "table": "ai_score_write",
  "rows": [
    {"user_id": 1001, "score": "92.5", "summary": "测试数据"}
  ]
}
```

- Token 绑定数据源、输入插件、允许表和允许操作；允许表与请求表按目标驱动的大小写规则解析到同一个真实物理对象后，才用该对象生成 SQL。
- JSON 解析、元数据/表授权和 SQL 执行在工作线程完成；请求线程只做 Token/Content-Type 初检和按字节有界的请求体读取，响应通过 `DeferredResult` 完成。
- 支持 `INSERT`/`SELECT`/`UPDATE`/`DELETE`；`SELECT` 显式列出 columns，limit 默认 100、最大 1000，读取 `limit+1` 判断 `truncated`；`UPDATE`/`DELETE` 必须有非空 where，主键列和生成列不可更新。
- where 只支持 AND 数组及 `eq`/`in`/`isNull`/`isNotNull`；最多 20 个条件，单个 in 最多 100 个值，where 绑定参数最多 500。
- INSERT 同请求各行字段集合必须一致；未知列、生成列/自增列、缺失必填列和类型不匹配会被拒绝；`UPDATE` 主键/生成列和未知列会被拒绝；条件与更新值全部参数化绑定。
- `SELECT` 结果显式转换类型：BIGINT、DECIMAL/NUMERIC 返回字符串；二进制、LOB 和复杂类型返回 422；文本列按字符流有界读取，行与最终响应按 JSON 字节有界计数，超过 `data.select.max-response-bytes` 返回 422 `RESPONSE_TOO_LARGE`，不输出半截 JSON。应用预算不保证 JDBC 驱动内部预取/缓冲内存。
- 统一调度沿用全局并发 10、单源并发 5、等待队列 100；接收并发/内存、排队超时/内存、执行预算 15 秒、HTTP 异步超时 50 秒和停机排空 30 秒均按配置/启动快照生效。队列满、排队/接收内存不足、接收并发满、排队超时分别返回 429 `DATA_QUEUE_FULL`、`DATA_QUEUE_MEMORY_LIMIT`、`DATA_INTAKE_MEMORY_LIMIT`、`DATA_INTAKE_BUSY`、`DATA_QUEUE_TIMEOUT`，均带 `Retry-After`；单请求体超限返回 413。
- 数据面执行预算到期或 HTTP 超时/断开时尽力取消 Statement 并等待 worker 真正结束；执行许可不会因 HTTP 完成提前归还。排队/接收/执行拒绝、取消和超时记录 traceId 与原因。`DataRuntimeService` 提供持久化校验、restart-required 标记及配置/指标/连接池内部快照；Step 7 通过 `/api/admin/settings` 和 `/api/admin/data-runtime` 向管理员开放。
- 同表并发不增加 JVM 表锁；本地并发是每实例限制。启动 `server.shutdown=graceful`，数据面先于 Web 服务器停机；容器终止宽限期须大于实际排空预算 + 2 秒清理余量（默认 30 秒排空建议至少 60 秒）。详细边界见 [docs/STEP6_ACCEPTANCE.md](docs/STEP6_ACCEPTANCE.md)。

### 旧兼容：`POST /api/insert`

```http
POST /api/insert
X-API-Key: <key>
Content-Type: application/json

{
  "requestId": "run-20261221-0001",
  "table": "ai_score_write",
  "insert_data": [
    {"user_id": 1001, "score": 92.5, "summary": "测试数据"}
  ]
}
```

成功响应：

```json
{"code":0,"message":"ok","requestId":"run-20261221-0001","table":"AI_SCORE_WRITE","rows":1,"affected":1}
```

- `insert_data` 支持对象（单行）和数组（多行）；一次最多 1000 行。
- JSON 的 key 就是目标表的列名；列名会按目标表元数据做大小写不敏感匹配，未知列返回 400。
- 表必须在 API Key 的允许表清单里，否则返回 403。
- API Key 通过 `X-API-Key` 请求头传递。
- 目标表名、列名经校验和引用，值全部参数化绑定；不执行任意 SQL 字符串或 SQL 模板。
- 同一请求的写入在一个事务内完成（数据源显式配置 `ALLOW_NON_TRANSACTIONAL` 时，单行 INSERT 响应和日志标记 `transactional:false`；多行 INSERT 返回 422 `ATOMIC_BATCH_UNSUPPORTED`）。
- `requestId` 不传时自动生成；调用日志会记录它。

错误响应统一为：

```json
{"code":400,"message":"错误原因"}
```

## 管理端

启动后端后直接访问 `http://127.0.0.1:3316/`。

本地默认管理员：

- 用户名：`admin`
- 密码：`admin`

首次登录会被要求修改密码。默认值只用于开发；生产环境请通过环境变量覆盖：

- `APP_ADMIN_USERNAME`
- `APP_ADMIN_PASSWORD`
- `APP_CRYPTO_KEY`：AES-256 key 的 Base64，必须 32 字节；数据库里的数据源密码用 AES-GCM 加密。
- `APP_JWT_SECRET`：至少 32 字节的 Base64 密钥。
- `APP_COOKIE_SECURE=true`：生产 HTTPS 环境启用 Secure Cookie。

登录接口使用 JSON 请求；access token 由前端保存在内存中并通过 `Authorization: Bearer` 发送。refresh token 是 HttpOnly Cookie，`/api/auth/refresh` 与 `/api/auth/logout` 需要 Origin 和 CSRF 校验。完整接口契约见 [docs/openapi.yaml](docs/openapi.yaml)。

管理员 API 概要（除登录/注册/公开配置/刷新外，需要管理员 access token）：

| 方法与路径 | 作用 |
|---|---|
| `POST /api/auth/login` | JSON 登录，设置 refresh/CSRF Cookie |
| `POST /api/auth/refresh` | 轮换 refresh token，签发新 access token |
| `POST /api/auth/logout` | 撤销当前 refresh family，清除 Cookie |
| `GET /api/auth/me` / `POST /api/auth/change-password` | 当前用户 / 改密 |
| `GET /api/auth/public-config` / `POST /api/auth/register` | 注册开关 / 注册 |
| `/api/admin/users/**` | 用户列表、创建、角色/启停、重置密码 |
| `/api/admin/tokens/**` | 机器 Token 列表、创建、编辑、撤销、轮换 |
| `/api/admin/input-plugins` | 已安装输入插件列表 |
| `/api/admin/jdbc-drivers/**` | 驱动列表、上传、启停、删除 |
| `/api/admin/datasources/**` | 数据源 CRUD、连接测试、表列元数据 |
| `/api/admin/api-keys/**` | 旧 API Key 兼容接口 |
| `/api/admin/logs` / `/api/admin/logs/page` | 旧 INSERT 调用日志（数组兼容 / SQL 分页） |
| `/api/admin/data-call-logs` | 机器 Token 数据调用日志（SQL 分页与时间过滤） |
| `/api/admin/settings` | 设置中心读取 `{version,items}` / 带全局版本和行版本的原子更新 |
| `/api/admin/runtime`（兼容别名 `/api/admin/data-runtime`） | 数据面持久化/生效配置、指标和连接池快照 |
| `/api/admin/audit-logs` | 管理操作审计（SQL 分页） |
| `/api/admin/cleanup-runs` | 清理历史（SQL 分页）与立即清理 |
| `/api/admin/users/page`、`/jdbc-drivers/page`、`/datasources/page`、`/tokens/page`、`/api-keys/page` | 新页面的 SQL 分页入口；旧数组接口保留兼容 |

## 技术栈

- Java 17
- Spring Boot 4.2.1
- Maven（项目带 Maven Wrapper，IDEA 也可以使用自带 Maven）
- Spring MVC 拦截器、Spring Security Crypto、Nimbus JOSE+JWT
- Spring JDBC、HikariCP、Flyway
- H2（本地元数据库）/ MySQL（生产元数据库）
- Vue 3 + Vite + Element Plus（管理端）

## 本地运行

后端使用 H2 文件元数据库，默认位置 `backend/data/ingest-meta.mv.db`，服务端口 `3316`。

在 IDEA 中打开项目根目录，等待 Maven 导入，运行 `AiIngestGatewayApplication`；或者在终端执行：

```powershell
cd backend
.\mvnw.cmd spring-boot:run
```

前端已经构建进 `backend/src/main/resources/static`，后端启动后可直接访问 `http://127.0.0.1:3316/`。

前端开发模式（需要 Node.js / pnpm）：

```powershell
cd frontend
pnpm install
pnpm dev
```

Vite 开发服务器会把 `/api` 代理到 `http://127.0.0.1:3316`。重新构建前端：

```powershell
pnpm build
```

构建产物会写入 `backend/src/main/resources/static`。

## 部署超时与停机

- 数据面默认执行预算 15 秒、HTTP 异步超时 50 秒、停机排空 30 秒；`server.async-timeout-seconds` 和 `data.shutdown-drain-seconds` 是配置项。HTTP 客户端/反向代理超时应大于异步总超时并留余量。
- 应用启用 `server.shutdown=graceful`。数据面 `DataPlaneLifecycle` 先于 Web 服务器的 graceful-shutdown 运行：先停数据准入并返回 503 `SERVICE_DRAINING`，取消队列任务，等待已开始任务；超时后记录仍未结束的任务，再依次关闭目标连接池、驱动 classloader 和调度线程。
- `spring.lifecycle.timeout-per-shutdown-phase` 默认 `${APP_SHUTDOWN_TIMEOUT:305s}`，足以覆盖 `data.shutdown-drain-seconds` 最大值 300 秒加 2 秒清理余量。`APP_SHUTDOWN_TIMEOUT` 是 Spring 生命周期等待上限，不是容器宽限期。
- 容器终止宽限期（Docker stop timeout / Kubernetes `terminationGracePeriodSeconds`）必须大于实际排空预算 + 2 秒清理余量，并留出响应/清理余量。默认 30 秒排空建议至少 60 秒；若把排空调到更高值，必须同步提高容器宽限期和 `APP_SHUTDOWN_TIMEOUT`。
- `server.tomcat.threads.max` 默认 100，可通过 `SERVER_TOMCAT_MAX_THREADS` 覆盖，重启生效。数据面其他重启生效项和动态项见 [docs/STEP6_ACCEPTANCE.md](docs/STEP6_ACCEPTANCE.md)。
- 清理调度 `cleanup.schedule` 默认 `0 30 2 * * *`（UTC，重启生效）；`log.call.retention-days`、`log.audit.retention-days` 和 `cleanup.batch-size` 在每次清理时读取。
- 停机期间设置中心拒绝修改运行配置；设置、配置、指标和连接池快照通过 `/api/admin/settings`、`/api/admin/data-runtime` 获取，均要求管理员 access token。

## 本地测试数据

本地测试可配置一个 H2 目标库，例如：

```powershell
cd backend
$h2 = "$env:USERPROFILE\.m2\repository\com\h2database\h2\2.5.252\h2-2.5.252.jar"
java -cp $h2 org.h2.tools.Shell ^
  -url "jdbc:h2:file:./data/target-demo;MODE=MySQL;DB_CLOSE_ON_EXIT=FALSE" ^
  -user sa ^
  -sql "CREATE TABLE AI_SCORE_WRITE (ID BIGINT AUTO_INCREMENT PRIMARY KEY, REQUEST_ID VARCHAR(128), USER_ID BIGINT, SCORE DECIMAL(10,2), SUMMARY VARCHAR(2000), CREATED_AT TIMESTAMP DEFAULT CURRENT_TIMESTAMP)"
```

然后在后台配置 H2 数据源（JDBC URL 用上面的 URL，用户名 `sa`，密码留空）；创建旧 API Key 后可调用 `POST /api/insert`，或在 Token 页面选择 `AI_SCORE_WRITE` 创建机器 Token 后调用 `POST /api/v1/data`。第 5 步已实现机器 Token 的 JSON 基础 CRUD，第 6 步两个入口共用统一调度与停机控制。

## 当前限制

- 第 5 步实现 JSON + 基础 CRUD；不支持分页、排序、聚合、JOIN、复杂 DSL 或字段级权限，这些属于后续计划或专门设计。
- 第 6 步已实现统一接收/排队/执行调度、执行中取消、单源并发、接收/排队内存预算和优雅停机；元数据仍每次按真实 JDBC 元数据解析，缓存尚未接入。数据面限额只约束网关实际读取/保留的内容，不覆盖解析对象图或 JDBC 驱动内部预取。
- 第 7 步已补设置中心、数据/旧接口调用日志、管理审计、清理任务与记录、用户页面和运行状态页面；数据面配置/状态现通过 ADMIN 接口提供。设置中心不保存密码/Token 等敏感配置，敏感值仍只从环境变量提供。设置中心展示持久化值、默认值、当前生效值和待重启状态；管理页面使用 SQL 分页。
- 运行状态页每 5 秒轮询当前实例，离开即停止；指标不是集群聚合。真实 Edge 浏览器验收脚本见 `scripts/verify-step8-browser.ps1`，Step 8 截图见 `docs/step8-screenshots/`。
- 登录失败计数在当前单实例内存中，进程重启后清零；多实例部署需要共享存储方案。V1 默认推荐单实例。
- endpoint 模板 CRUD 尚未实现；机器 Token 当前直接配置数据源、插件、允许表和操作。
- 元数据缓存尚未接入；`metadata.cache-ttl-seconds` 不在设置中心展示，当前也不驱动缓存。日志清理为每实例定时执行，不提供跨实例分布式调度锁；`cleanup_run` 历史按 365 天清理。
- 配置缓存按实例隔离：实例 A 保存动态设置不会立即失效实例 B 的缓存；登录失败计数、清理互斥也按实例隔离。V1 不支持多实例配置传播和集群清理保证，不能把“两个进程启动成功”当作多实例部署验收通过。详见 [docs/STEP8_ACCEPTANCE.md](docs/STEP8_ACCEPTANCE.md)。
- 管理审计记录管理端变更请求、操作者、结果、来源 IP 和 traceId，不记录请求体、查询串、Token 或密码；设置/用户/Token 的成功审计与业务同事务，数据源/驱动/清理在完成后 fallback 写入。认证失败沿用登录失败锁定/限速，不写入管理审计。完整异常只进入服务端诊断日志。
- 生产元数据库使用 MySQL；H2 仅用于开发和自动化测试。真实 MySQL 验证、备份恢复和部署要求见对应文档。
