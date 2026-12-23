# 部署说明（V1 单实例）

适用版本：v1.2.0；数据库 schema V8。V7 增加数据源能力和用户授权，V8 增加 Token 归属及 table-info 权限；V1～V6 未修改。旧 Step 8 记录为历史验收，本轮证据见 V1_2_STEP6_ACCEPTANCE.md。

**V1 默认且推荐单实例部署。** 多实例的共享数据库约束、清理互斥、配置缓存和登录失败计数边界见 [STEP8_ACCEPTANCE.md](STEP8_ACCEPTANCE.md) 第十节；不能把“两个进程启动成功”视为多实例部署验收通过。

## 1. 前置组件

- JDK 17（本次验收 `17.0.21.1`）。
- 生产元数据库：MySQL 8.x（本次验收 `8.3.0`），单独创建 gateway 元数据库和专用账号。H2 仅用于开发和自动化测试。
- 目标业务库：由 ADMIN 在管理端配置；目标凭据由 `APP_CRYPTO_KEY` 加密后存入元数据库。
- 反向代理/负载入口终止 HTTPS。应用本身不直接提供 TLS。
- 持久化目录用于 JDBC 驱动 jar，挂载到 `APP_STORAGE_ROOT/plugins/jdbc` 所在卷。

## 2. 必需环境变量

不要把生产密钥写入 Git、脚本、命令参数、报告或截图。

| 变量 | 说明 |
|---|---|
| `SPRING_DATASOURCE_URL` | MySQL 元数据库 JDBC URL，例如 `jdbc:mysql://db:3306/gateway_meta?...&useSSL=true&serverTimezone=Asia/Shanghai`。生产应启用 MySQL TLS。 |
| `SPRING_DATASOURCE_USERNAME` | 专用元数据库账号。根账号不应交给网关。 |
| `SPRING_DATASOURCE_PASSWORD` | 从密钥管理注入。 |
| `SPRING_DATASOURCE_DRIVER_CLASS_NAME` | `com.mysql.cj.jdbc.Driver`。 |
| `APP_CRYPTO_KEY` | 32 字节随机 AES-256 key 的 Base64。用于加密数据源密码。**丢失或更换会使已有数据源密码无法解密。** |
| `APP_JWT_SECRET` | 至少 32 字节随机 Base64 密钥。 |
| `APP_ADMIN_USERNAME` / `APP_ADMIN_PASSWORD` | 仅首次空库初始化管理员时生效；之后修改环境变量不会重置已有管理员密码。 |
| `APP_COOKIE_SECURE` | 生产 HTTPS 必须为 `true`。本次验收的无 TLS 本地验证使用 `false`。 |
| `APP_ALLOWED_ORIGINS` | 浏览器访问的公开 Origin，逗号分隔；必须与 HTTPS 域名完全一致。 |
| `APP_STORAGE_ROOT` | 持久化目录；驱动上传目录默认是其中的 `plugins/jdbc`。 |
| `SERVER_PORT` | 默认 `3316`。如另设端口，同步修改健康检查、反向代理和 Origin。 |
| `APP_SHUTDOWN_TIMEOUT` | 默认 `305s`。必须大于 `data.shutdown-drain-seconds` 加清理余量。 |
| `SERVER_TOMCAT_MAX_THREADS` | 默认 `100`；重启生效。 |

`APP_COOKIE_SECURE=true`、`APP_ALLOWED_ORIGINS=https://gateway.example.com`、HTTPS 反向代理三者需要同时配置。

## 3. 元数据库与迁移

1. 创建独立元数据库与账号。Flyway 需要 `CREATE/ALTER/INDEX/DROP` 等迁移权限；运行时可收敛为业务表的 DML 权限，但升级窗口需临时放开 DDL。
2. 应用以 `spring.flyway.enabled=true` 启动，自动迁移到 V8：V3 增加 `cleanup.schedule`，V4 增加 `admin_settings_state`，V5 增加六个查询索引，V6 增加 api_token_archive 软删除标记表，V7 增加授权与当前指针，V8 增加 Token 归属和独立 table-info。
3. 真实 MySQL 迁移已分别验证空库 V1→V5、带旧用户/数据源/API Key 数据从 V1 升级、重复启动无重复迁移、旧密码哈希保留。脚本：`scripts/verify-mysql-migration.ps1`。
4. 不要在已有生产 schema 上手改 `flyway_schema_history`。升级前先做可恢复备份。
5. schema V4/V5 是新增表/索引，但**应用代码不支持自动 down migration**；回退见 [RELEASE_CHECKLIST.md](RELEASE_CHECKLIST.md)。

## 4. 启动与健康检查

```powershell
# 示例；生产应由服务管理器注入密钥并启动
java -jar ai-ingest-gateway-1.2.0.jar
```

- 本地启动后的管理端入口：`http://127.0.0.1:3316/`。
- 无认证健康探测：`GET /api/auth/public-config` 返回 200。
- 首次启动管理员被要求修改密码；注册默认关闭。
- 启动日志检查 Flyway 版本、数据面配置快照、是否发生清理调度注册和驱动目录。
- 反向代理健康检查应允许 `/api/auth/public-config`，不要暴露 H2 console（默认关闭）。

## 5. 反向代理与超时

- 终止 TLS；把 `/`、`/api/**` 转发到单实例 `SERVER_PORT`。
- 保留 `Set-Cookie`（refresh_token 为 HttpOnly、SameSite=Strict、Path=/api/auth；csrf_token 为可读、Path=/），并保留 `X-Trace-Id`。
- 代理读超时必须覆盖数据面 HTTP 异步上限（默认 `server.async-timeout-seconds=50`）和可能的清理请求；建议至少 120 秒，并给清理/管理操作留余量。
- 浏览器请求的 `Origin` 必须命中 `APP_ALLOWED_ORIGINS`。反代必须保留 `Origin` 请求头。
- 不启用跨域通配符。V1 管理端与数据 API 同源部署。
- 如果反代改写源 IP，管理审计里的来源 IP 可能显示代理地址；本次验收没有引入通用转发头信任策略。

## 6. 目录与持久化

- `APP_STORAGE_ROOT` 使用独立、可持久化、仅运行账号可写目录。
- 上传的 JDBC 驱动在 `APP_STORAGE_ROOT/plugins/jdbc`；`storage.jdbc-dir` 在启动时固定，修改后显示待重启，不会移动既有文件。
- 该目录与元数据库必须成对备份。只恢复数据库不恢复插件目录，会导致驱动无法加载；只恢复插件目录不恢复数据库，会导致引用丢失。
- `APP_CRYPTO_KEY` 与 `APP_JWT_SECRET` 不放入备份文件或应用目录，由部署系统的密钥管理恢复。

## 7. 运行配置与停机

- 启动读取：`data.execution.queue-capacity`、`data.execution.queue-memory-mb`、`data.intake.memory-mb`、`server.async-timeout-seconds`、`cleanup.schedule`、`storage.jdbc-dir` 等重启生效项。
- 动态生效：全局并发、排队超时、执行预算、重试间隔、接收并发、单请求体上限、语句超时、停机排空等。修改后以“当前生效/待重启”页面为准。
- 停机顺序：数据面先停止准入并排空/取消排队，再关闭目标连接池、驱动类加载器、调度线程，最后才完成 Web 服务器优雅停机。
- `server.shutdown=graceful`、`spring.lifecycle.timeout-per-shutdown-phase=${APP_SHUTDOWN_TIMEOUT:305s}`；`data.shutdown-drain-seconds` 默认 30 秒。容器/进程管理器的终止宽限期必须显著大于排空预算 + 清理余量（建议至少 90 秒，若队列/停机预算调大则同步放宽）。
- 停止期间新数据请求应得到 `SERVICE_DRAINING`（实际打包应用优雅停止演练见 Step 8 验收）；排队任务收到终态，不执行。强制杀进程不保证管道内 HTTP 响应，但元数据库/配置/Token/驱动目录保留；未写完的调用日志可能存在缺口，不能承诺强杀前每次执行都有完整日志。
- 不使用 `kill -9` 作为正常发布手段。

## 8. 安全与运行边界

- 管理端与数据 API 分权：ADMIN 配置数据源能力/用户授权/Token；USER 通过 /api/me 自助管理自己的 Token，不能调用 `/api/admin/**`；机器 Token 不能访问管理 API。
- 敏感配置只来自环境变量/部署密钥，不在设置中心返回或修改。
- Token 明文只在一次创建/轮换对话框中显示；前端不写入 localStorage/URL。
- 管理审计不记录请求体、密码、原始 Token、凭据 URL、SQL 或异常栈。数据源/驱动/清理的成功审计在请求完成后写入；设置/用户/Token 的成功审计与业务同事务。
- 清理四任务只处理元数据日志表，不修改目标业务库。清理为单实例互斥。
- 运行指标是当前实例快照，不是集群聚合。
- 元数据备份/恢复演练见 [BACKUP_RESTORE.md](BACKUP_RESTORE.md)。恢复的是网关配置/元数据，不是目标业务库数据。
- V1.2 包含 USER 数据源授权与自助 Token；不包含应用/应用成员模型、endpoint 模板、元数据缓存或集群协调。

## 9. 升级与回退边界

- Step 8 验收发行版与基线 `c2123c3` 使用同一应用代码和 schema V5；Step 8 只增加验收/测试/文档/OpenAPI 约束。
- 从 Step 8 回退到 `c2123c3` 不涉及 schema 回退（未新增迁移）。仍建议先备份。
- 从 schema V5 回退到更早应用（如 Step 6 的 V2 或 Step 7 首版 V3）时，必须先恢复对应版本的元数据库备份；不要只替换 jar 后让旧/新 Flyway 混用。
- 没有经过实测的自动 down migration，不承诺 `flyway undo` 或手工 DDL 回退。

## 10. 发布前确认

执行 [RELEASE_CHECKLIST.md](RELEASE_CHECKLIST.md) 的发布前检查，并保留以下证据：

- 当前提交、JDK/Maven/Node/pnpm/MySQL/浏览器版本。
- 后端测试、前端测试/构建、打包、MySQL 迁移/端到端、真实浏览器、性能与故障验收结果。
- 元数据/插件目录备份恢复演练和回退方案。
- 未验证项、风险、发布阻塞项。**发布候选条件不等于已获准上线。**

## V1.2 升级与回滚

升级前停止应用，备份 MySQL 元数据库、APP_STORAGE_ROOT、服务配置和私有环境配置，保留原 JAR。使用相同 APP_CRYPTO_KEY/APP_JWT_SECRET 启动 1.2.0，Flyway 自动执行缺失的 V7/V8；历史 Token 归类为 ADMIN，table-info 默认 false。不要重置已有账号密码。

回滚不是只换旧 JAR：先停新程序，恢复升级前元数据库与对应驱动/配置，再启动旧程序。升级后新增授权、Token、配置的恢复边界以备份时间为准；目标业务库写入不由网关元数据备份回滚。禁止修改历史 Flyway checksum 或在未恢复元库时让旧程序连接 V8。

本次已有内网 HTTP 部署配置会保留；这不等同于已验证 HTTPS。开放外网前按本文 HTTPS/Origin/Cookie 要求配置并验证，不在升级中擅自变更其他服务。
