# ai-ingest-gateway 架构蓝图（可插拔写入网关）

版本：0.2  
状态：给实现 AI / 开发同学的技术蓝图（包含业务背景与实现要求）  
现有项目：`D:\ai\work_space\deepseek\ai-ingest-gateway`（Java 17 / Spring Boot 4.2.1 / Vue 3 的 MVP）

---

## 0. 核心决策速览

- **单体 + 插件化**：一个 Spring Boot 服务、一个元数据库；输入格式和 JDBC 驱动通过 SPI/驱动包扩展，不拆微服务。
- **控制面/数据面分离**：管理后台配置数据源、驱动、endpoint、token、系统设置；写入接口只做 token 校验、解析、校验、参数化写入、日志。
- **JDBC 驱动可插拔**：后台可上传驱动 jar、登记驱动类；数据源填 JDBC URL，不再写死 `DbType` 枚举。
- **输入格式可插拔**：定义 `IngestInputPlugin` SPI；首版内置 JSON 插件，后续 Excel 以新插件加入，功能列表自动显示。
- **认证按需求使用 Spring 拦截器**：管理端用 JWT access + refresh token；写入端用绑定 endpoint 的 opaque token；默认 `admin/admin`，首次登录强制改密。
- **配置分层**：启动必需参数用环境变量/`application.yml`；运行参数存 `system_config`，后台可改；如日志保留天数、驱动目录、上传限制、token TTL 等。
- **日志清理**：`ingest_log` 按保留天数定时分批清理；管理端可查日志。
- **风险边界**：上传并执行 JDBC jar 等价于代码执行，必须仅限可信管理员；注册默认关闭；生产建议 HTTPS + MySQL 元数据库。

---

## 1. 业务背景

公司数据平台有一个 001 AI 平台（云 SaaS / 类似 Dify）。平台工作流里通常是：

1. 数据库检索节点取业务数据；
2. AI 节点加工、判断、生成内容；
3. 平台前置节点完成字段映射、格式整理；
4. 最后通过 HTTP 节点 POST 到外部服务，将最终数据写入业务数据库。

因此需要部署一个受控的写入网关：

- 接收 AI 平台 HTTP 节点的 POST；
- 根据管理端配置的数据源，把最终列值写入 JDBC 目标库；
- **字段映射、AI 转换都在平台前置节点完成**，网关不再做字段映射；
- 支持管理后台登录、注册、数据源配置、连接测试；
- 支持 future：管理后台可以上传 JDBC 驱动 jar，从而接入不同数据库；
- 对接入格式可插拔：第一版只支持 JSON，后续可以增加 Excel 等输入格式；
- 基本运行参数可配置：驱动 jar 存放路径、日志保留天数、文件上传限制、token 时长等；
- 写入入口需要 token 授权；
- 管理端需要登录认证，默认账号 `admin / admin`。

### 1.1 当前 MVP 已具备

- Spring Boot 4.2.1 / Java 17 后端；
- 管理员登录（目前是 Spring Security 表单会话登录）；
- 数据源 CRUD、连接测试、表清单读取；
- API Key 管理：Key 绑定数据源和允许写入的表；
- `POST /api/insert`：JSON、`insert_data`、参数化批量 INSERT；
- 调用日志；
- Vue 3 管理端：登录、数据源、API Key、调用日志。

### 1.2 本次升级目标

把当前固定实现升级为：

1. **JDBC 驱动可插拔**：管理端能上传 jar、登记驱动类，数据源通过 JDBC URL 和驱动配置；
2. **输入格式可插拔**：核心不依赖 JSON，注册的输入插件会出现在“接入能力/功能列表”；
3. **认证升级**：Spring 拦截器 + Token（管理端 JWT，写入端 endpoint token），支持注册、默认 `admin/admin`；
4. **配置中心**：大部分参数后台可配置，日志按保留天数清理；
5. **保持写入链路的简单可靠**：不执行任意 SQL，继续使用参数化 INSERT。

### 1.3 非目标

- 不做字段映射 UI（映射在上游 AI 平台）；
- 不做完整 ETL 调度平台；
- 第一版不做多租户、复杂 RBAC、SSO；
- 不做任意 SQL 模板执行；
- 不把上传的 jar 当作安全沙箱（见风险章节）。

### 1.4 主要角色

- 管理员：登录管理端，上传驱动，配置数据源/端点/token/系统设置，查看日志；
- AI 平台：通过 endpoint token 调用写入接口；
- 运维：部署配置、目录权限、数据库账号、备份、HTTPS；
- 开发：新增输入插件（如 Excel）。

---

## 2. 术语

- **JDBC Driver（驱动插件）**：一个 jar + 驱动类名，用于连接某类数据库。内置驱动（MySQL/StarRocks/H2）可在代码中，也允许后台上传。
- **Data Source（数据源）**：一个具体的 JDBC 连接配置（驱动、URL、账号、密码、连接池参数）。
- **Input Plugin（接入能力/输入处理器）**：把请求内容（JSON、Excel、将来其他格式）解析成统一的“行数据”的插件。首版内置 `json`。
- **Ingest Endpoint（写入端点/对接点）**：一套写入配置：endpoint code、输入插件、数据源、允许写入的表、插件参数、启用状态。
- **Ingest Token**：给 AI 平台调用的 token，绑定到某个 endpoint；与管理员登录 token 分开。
- **System Config（系统配置）**：后台可改的运行参数，与部署级 bootstrap 配置分开。
- **Ingest Log（调用日志）**：每次写入调用的结果、行数、耗时、错误等，按保留天数清理。

---

## 3. 总体架构

```
                  ┌─────────────────────────────┐
                  │ 001 AI 平台 HTTP 节点        │
                  │ Authorization: Bearer <token>│
                  └──────────────┬──────────────┘
                                 │ POST /api/ingest/{endpointCode}
                                 ▼
                  ┌─────────────────────────────┐
                  │ IngestTokenInterceptor       │ 校验 endpoint token
                  └──────────────┬──────────────┘
                                 ▼
                  ┌─────────────────────────────┐
                  │ IngestDispatcher             │ 按 endpoint.inputPlugin 选择插件
                  └──────────────┬──────────────┘
                                 ▼
          ┌────────────────────────────────────────────┐
          │ InputPluginRegistry                        │
          │  ├─ JsonInputPlugin（内置）                │
          │  ├─ ExcelInputPlugin（后续插件）           │
          │  └─ 外部插件 jar（ServiceLoader）          │
          └────────────────────┬───────────────────────┘
                               │ ParsedInput{table, requestId, rows}
                               ▼
                  ┌─────────────────────────────┐
                  │ Table/Column Validator +    │  用目标库 JDBC 元数据校验
                  │ Transactional Batch Writer  │  参数化 INSERT，事务提交
                  └──────────────┬──────────────┘
                                 │
             ┌───────────────────┼────────────────────┐
             ▼                   ▼                    ▼
      DataSourceRegistry   IngestLogRepository   SystemConfigService
             │                   │                    │
             ▼                   ▼                    ▼
      DriverRegistry      Metadata DB          Metadata DB
      + Hikari pools
      + uploaded JDBC jars
                                 
Browser Admin SPA ──JWT──> AdminAuthInterceptor ──> /api/admin/**
                      │
                      └─ bcrypt 密码、JWT/refresh token
```

### 3.1 分层原则

1. **控制面与数据面分离**
   - 控制面：登录、用户、数据源、驱动、输入插件列表、endpoint、token、系统配置；
   - 数据面：`/api/ingest/{endpointCode}` 的解析、校验、写入、日志。
2. **输入格式与写入逻辑分离**
   - 输入插件只负责“解析成行数据”；
   - 表/列校验、类型转换、参数化 INSERT 是公共能力，所有插件复用。
3. **连接驱动与业务连接配置分离**
   - 驱动 jar 负责类加载；
   - 数据源只保存 JDBC URL、账号、密码和连接池参数。
4. **配置分层**
   - 启动前必须知道的配置用 `application.yml`/环境变量；
   - 运行期可调的配置存 `system_config` 表，由后台修改。
5. **先单体，后拆分**
   - 一个 Spring Boot 进程、一个元数据库；插件以 jar/模块方式加入，不先拆微服务。

---

## 4. 技术栈与工程结构

- Java 17
- Spring Boot 4.2.1（当前仓库版本；注意 Jackson 3 的包名是 `tools.jackson.*`）
- Maven
- 元数据库：本地 H2；生产 MySQL 8
- Spring JDBC + HikariCP + Flyway；不使用 JPA 管理动态目标库
- 前端 Vue 3 + Vite + Element Plus

### 4.1 推荐 Maven 结构

```
ai-ingest-gateway/
  backend/                         Spring Boot 服务
  ingest-plugin-api/               输入插件 SPI 接口（独立小模块）
  backend/src/main/java/.../
    auth/                          token、interceptor、user service
    plugin/input/                  注册表、内置 JSON 插件
    plugin/jdbc/                   驱动 jar 上传、加载、生命周期
    datasource/                    数据源与连接池
    endpoint/                      ingest endpoint / token
    ingest/                        调度、解析结果、writer
    config/                        配置服务、拦截器注册
    log/                           调用日志与清理
    common/                        异常、响应、工具
  frontend/                        Vue 3 管理端
  data/                            运行数据（gitignore）
    ingest-meta.mv.db
    target-demo.mv.db
    plugins/jdbc/                  上传的 JDBC jar
    plugins/input/                 外部输入插件 jar（后续）
```

> 如果暂时不想拆 Maven 多模块，可把 `ingest-plugin-api` 先放在 `backend` 的一个 package 中；但外部输入插件 jar 必须依赖一个独立的 API 包，推荐尽早建立该模块。

---

## 5. 数据模型

以下为生产 MySQL 兼容设计，本地 H2 `MODE=MySQL`。所有表由 Flyway 管理。

### 5.1 用户与 token

`sys_user`

| 字段 | 说明 |
|---|---|
| id | 主键 |
| username | 唯一 |
| password_hash | BCrypt |
| role | `ADMIN` / `USER` |
| enabled | 是否启用 |
| token_version | 密码修改/强制下线时递增，JWT 校验用 |
| must_change_password | 首次登录/默认密码强制改密 |
| created_at / updated_at | 时间 |

`user_refresh_token`

| 字段 | 说明 |
|---|---|
| id | 主键 |
| user_id | 用户 |
| token_hash | SHA-256，不存明文 |
| expires_at | 过期时间 |
| revoked_at | 撤销时间，可空 |
| created_at | 时间 |

### 5.2 驱动与文件

`plugin_file`（通用文件元数据，也可只用于 JDBC jar）

| 字段 | 说明 |
|---|---|
| id | 主键 |
| kind | `JDBC_DRIVER` / `INPUT_PLUGIN` |
| original_name | 上传文件名 |
| stored_path | 服务端实际路径（相对/绝对均可，建议绝对） |
| size_bytes | 大小 |
| sha256 | 文件校验 |
| uploaded_by | 管理员用户 id |
| created_at | 上传时间 |

`jdbc_driver`

| 字段 | 说明 |
|---|---|
| id | 主键 |
| code | 唯一，例如 `mysql`、`dm8` |
| name | 显示名 |
| driver_class | 实现 `java.sql.Driver` 的类名 |
| jar_file_id | 关联 `plugin_file`；内置驱动可为空 |
| version | 驱动版本 |
| builtin | 是否内置 |
| enabled | 是否启用 |
| created_at / updated_at | 时间 |

内置驱动建议 seeded：`mysql`、`starrocks`、`h2`（`builtin=true`，jar 为空）。

### 5.3 数据源

`data_source`

| 字段 | 说明 |
|---|---|
| id | 主键 |
| name | 唯一显示名 |
| driver_id | 关联 `jdbc_driver` |
| jdbc_url | 完整 JDBC URL，后台填写 |
| username | 数据库账号 |
| password_cipher | AES-GCM 密文 |
| pool_max / pool_min | 连接池大小 |
| connection_timeout_ms | 连接超时 |
| validation_timeout_ms | 校验超时 |
| enabled | 启用/停用 |
| created_at / updated_at | 时间 |

当前 MVP 的 `db_type`、`host`、`port`、`db_name` 可迁入 `jdbc_url`，不再作为核心字段；如果 UI 需要按类型生成 URL，可作为驱动上的可选模板。

### 5.4 输入能力与写入端点

`ingest_endpoint`

| 字段 | 说明 |
|---|---|
| id | 主键 |
| code | 唯一，URL 中使用，例如 `ai_score_write` |
| name | 名称 |
| input_plugin_code | `json` / `excel` / ... |
| data_source_id | 目标数据源 |
| allowed_tables | JSON 数组或 CSV，表名白名单 |
| options_json | 插件参数（如 JSON root path、Excel sheet 等） |
| enabled | 启用状态 |
| created_at / updated_at | 时间 |

`ingest_token`

| 字段 | 说明 |
|---|---|
| id | 主键 |
| endpoint_id | 所属 endpoint |
| name | token 备注 |
| token_hash | SHA-256，不存明文 |
| token_prefix | 展示用前缀 |
| expires_at | 可空 |
| enabled | 启用状态 |
| last_used_at | 最近使用时间 |
| created_at / updated_at | 时间 |

一个 endpoint 可以有多个 token，支持轮换和吊销。

### 5.5 调用日志

`ingest_log`

| 字段 | 说明 |
|---|---|
| id | 主键 |
| endpoint_id / token_id | 来源 |
| input_plugin_code | 本次使用的输入类型 |
| data_source_id / table_name | 目标 |
| request_id | 请求 id（如平台运行 id） |
| row_count / affected_rows | 行数 |
| status | `SUCCESS` / `FAILED` |
| error_code / error_message | 错误；message 截断 |
| duration_ms | 耗时 |
| file_name | Excel 等文件输入的文件名，可空 |
| created_at | 时间 |

索引：`(endpoint_id, created_at)`、`(created_at)`、`(request_id)`。

### 5.6 系统配置

`system_config`

| 字段 | 说明 |
|---|---|
| config_key | 主键 |
| config_value | 值 |
| value_type | `STRING` / `INT` / `BOOL` / `JSON` |
| group_name | 分组，如 `日志`、`存储`、`认证` |
| description | 说明 |
| restart_required | 是否重启生效 |
| updated_by / updated_at | 修改人/时间 |

可选：`admin_audit_log`（管理员操作：上传驱动、改配置、改 token、删数据源等），建议 P1 加。

---

## 6. 认证与授权设计

### 6.1 管理端登录

- 默认管理员：`admin / admin`，首次启动 `sys_user` 为空时创建；
- 密码用 BCrypt 存储；
- 支持 `APP_ADMIN_USERNAME` / `APP_ADMIN_PASSWORD` 覆盖默认值；
- **默认密码必须强制修改**：`must_change_password=true`；修改密码前，管理端接口（除改密、me、logout）返回 403 或前端强制跳改密页；
- 管理端使用 JWT access token + refresh token：
  - 登录：`POST /api/auth/login`，body 为 `application/x-www-form-urlencoded` 或 JSON（实现二选一，建议 JSON）；
  - 返回 `{accessToken, refreshToken, expiresIn, user}`；
  - access token：JWT（HS256，密钥从环境变量读取，不进数据库），默认 120 分钟；
  - refresh token：随机 opaque token，SHA-256 存 `user_refresh_token`，默认 7 天，刷新时轮换；
  - JWT claims：`sub(userId)`、`username`、`role`、`tv(tokenVersion)`、`jti`、`iat`、`exp`；
  - 密码修改、账号禁用、全部登出时递增 `token_version`，使旧 access token 失效；refresh token 同时撤销。
- 注册：
  - `POST /api/auth/register`；由 `auth.registration.enabled` 控制，**默认关闭**，内网管理场景建议保持关闭；如产品确实需要开放注册，可将开关设为 true；
  - 新用户默认角色 `USER`；如需审批，可增加 `auth.registration.approval-required`；
  - 公开配置接口只暴露 registration 是否开启，不暴露敏感设置。
- 登录安全：
  - 登录失败次数/锁定时间可配置；
  - 建议接入图形验证码或至少按 IP/用户名限流；
  - 所有生产访问走 HTTPS；token 放 `Authorization: Bearer`，不放 URL。

### 6.2 Spring 拦截器

按需求使用 Spring MVC `HandlerInterceptor`，而不是依赖 Session：

- `AdminAuthInterceptor`：拦截 `/api/admin/**`、`/api/auth/me`、`/api/auth/change-password`；
  - 从 `Authorization: Bearer` 读取 JWT；
  - 校验签名、过期时间、`token_version`、用户 enabled、角色；
  - 校验通过后把用户上下文放入 request attribute / ThreadLocal；
  - 失败返回 401/403 的统一 JSON；
  - `afterCompletion` 清理 ThreadLocal。
- `IngestTokenInterceptor`：拦截 `/api/ingest/**`；
  - 读取 `Authorization: Bearer`（可兼容 `X-API-Key`）；
  - 用 SHA-256 查 `ingest_token`，检查 enabled/expires/endpoint；
  - 保存 `AuthenticatedEndpoint` 到 request attribute；
  - 不读取或消费请求体，留给输入插件。
- 公开/排除路径：`/api/auth/login`、`/api/auth/register`、`/api/auth/refresh`、`/api/auth/public-config`、静态资源。
- 通过 `WebMvcConfigurer.addInterceptors` 注册，并设置 order。
- **不要同时保留当前 Spring Security 的 `formLogin`/Session 认证**，否则两套认证链会冲突。若保留 Spring Security，可仅使用 `BCryptPasswordEncoder`，或把同一 TokenService 配到 Security Filter；本蓝图默认是拦截器方案。
- 拦截器返回统一 JSON：`{"code":401,"message":"..."}`。

### 6.3 写入端 token

- 写入端使用 **opaque token**，不用 JWT；
- 生成：`at_` + 24+ 字节随机数，仅创建/轮换时显示一次；
- 存储 SHA-256 哈希和前缀；
- 绑定 endpoint；请求路径中的 endpoint code 必须和 token 所属 endpoint 一致；
- 支持启用/停用、过期时间、轮换、吊销、最近使用时间；
- 请求头：`Authorization: Bearer <token>`；兼容 `X-API-Key: <token>` 便于现有 HTTP 节点配置；
- 401 表示未认证/无效 token；403 表示 endpoint/token 不允许当前操作。

### 6.4 用户管理（可选，P1）

- 管理员列表、启用/禁用、重置密码、角色变更；
- 若开放注册，必须能禁用/删除用户；
- 不开放自删除最后管理员。

---

## 7. 可插拔 JDBC 数据源

### 7.1 后台“驱动管理”页面

字段：

- 名称、code、驱动类（`driver_class`）、版本、备注；
- jar 文件上传；
- 启用/停用、删除（被数据源引用时禁止删除）。

上传流程：

1. 仅 ADMIN；检查扩展名 `.jar`、文件大小、ZIP 文件头；
2. 保存到配置的 `jdbc-driver` 目录，使用 UUID 文件名，防止路径穿越；
3. 计算 SHA-256；可选扫描 `META-INF/services/java.sql.Driver` 自动提示驱动类；
4. 校验 `Class.forName(driverClass, true, driverClassLoader)` 后是 `java.sql.Driver` 实例；
5. 写 `plugin_file`、`jdbc_driver`；
6. 加载失败时不保留半条记录，返回明确错误。

### 7.2 驱动加载

- 每个上传 jar 使用独立 `URLClassLoader`（parent 为应用类加载器）；
- 不把驱动注册到全局 `DriverManager`（避免版本冲突和类加载器泄漏）；
- 连接池使用该 Driver 实例创建连接。推荐实现一个轻量 `DriverDataSource implements javax.sql.DataSource`，内部调用 `driver.connect(url, props)`；Hikari 以 `setDataSource(...)` 方式使用；
- 同一个 driver 的类加载器可复用；驱动版本更新/禁用/删除时，先关闭所有使用它的数据源连接池，再丢弃类加载器；
- 内置驱动（MySQL/StarRocks/H2）走应用 classpath，不走上传加载；
- 驱动加载失败或连接失败的错误信息要去敏（不含密码）。

### 7.3 数据源

- 选择驱动 + 填 JDBC URL、用户名、密码、连接池参数；
- 测试连接：建立临时连接，返回数据库产品/版本，不返回连接串里的敏感信息；
- 写入时用目标库 `ResultSetMetaData` 获取列名/类型，用 `DatabaseMetaData.getIdentifierQuoteString()` 获取标识符引用符，避免硬编码数据库类型；
- 数据源密码用 AES-GCM 加密，主密钥从环境变量读取；
- 连接池按 `data_source_id` 懒加载；更新/删除数据源时回收旧池；
- 数据源停用后 endpoint 写入返回 403；
- 连接测试使用与正式连接相同的驱动加载路径，确保“测试通过 = 真实可连”。

### 7.4 风险声明

上传 JDBC jar 并执行其代码等价于让上传者执行任意 Java 代码（RCE 等价）。必须：

- 仅可信管理员能上传；注册默认关闭；
- 文件存服务端受控目录，不放在 `static/`，禁止通过 HTTP 直接下载；
- 校验 jar 大小/哈希/扩展名；可加病毒扫描/签名校验；
- 生产更推荐驱动 jar 由运维预置到固定目录，后台只登记/选择；如果不需要动态上传，提供开关关闭上传或禁用上传接口。

---

## 8. 可插拔输入格式（接入能力）

### 8.1 SPI 接口（建议）

独立模块 `ingest-plugin-api`：

```java
public interface IngestInputPlugin {
    InputPluginDescriptor descriptor();
    ParsedInput parse(InputParseContext context) throws InputParseException;
}

public record InputPluginDescriptor(
    String code,              // json, excel
    String displayName,
    String version,
    String description,
    Set<String> contentTypes, // application/json, multipart/form-data
    boolean supportsFile,
    long maxBodyBytes,
    String configSchemaJson   // 可选，给管理端渲染插件参数
) {}

public record InputParseContext(
    String endpointCode,
    String contentType,
    Map<String, String> headers,
    Map<String, String> formFields,
    byte[] body,              // 或受控的 InputStream
    String fileName,
    String optionsJson,       // endpoint.options_json
    int maxRows
) {}

public record ParsedInput(
    String table,             // 本次目标表，可为空则用 endpoint 默认表
    String requestId,
    List<Map<String, Object>> rows
) {}
```

约束：

- 插件只负责解析，不连接业务库、不执行 SQL、不自行决定目标表白名单；
- 返回的行数据最终仍由公共 Writer 校验表/列/类型；
- 插件抛出的 `InputParseException` 是用户可读错误，不应包含堆栈/密钥；
- 插件必须是线程安全的（Spring 单例）。

### 8.2 内置 JSON 插件（第一版）

- descriptor：`code=json`，`contentTypes=application/json`，`supportsFile=false`；
- 解析请求体，要求 JSON 对象，读取：
  - `table`（必填，必须在 endpoint 允许表中）；
  - `requestId`（可选）；
  - `insert_data`（对象或对象数组）。
- 返回 `ParsedInput(rows)`；把 `insert_data` 的每一行转换为 `Map<String,Object>`；
- 最大行数、最大请求字节数由系统配置控制；
- 与当前 MVP 的请求契约保持兼容。

### 8.3 Excel 插件（后续）

- descriptor：`code=excel`，`contentTypes=multipart/form-data`，`supportsFile=true`；
- 请求为 multipart：`file` 文件、`table`、`requestId`；
- 解析第一张表/可配置 sheet，第一行作为列头，后续行转成 `Map`；
- 单文件大小、行数、sheet 名由配置/插件 options 控制；
- 依赖（例如 Apache POI）放在插件 jar 内或由插件模块声明；
- 后续插件只需实现 SPI 并注册，不需要改 IngestDispatcher、Writer、日志模型。

### 8.4 插件注册与“功能列表”

- 内置插件用 Spring `@Component` 实现 `IngestInputPlugin`；
- 外部插件 jar 放 `data/plugins/input/`，通过 `ServiceLoader<IngestInputPlugin>` 扫描；
- 启动时扫描；新增 jar 后通常需要重启（后续可加管理员“刷新插件”按钮，需处理旧类加载器泄漏）；
- `InputPluginRegistry` 汇总：
  - `GET /api/admin/input-plugins` → 列表（code、名称、版本、描述、contentTypes、source=builtin/jar、是否可用）；
  - 管理端“接入能力 / 功能列表”页面展示这些插件；
  - endpoint 配置页面的“输入格式”下拉框来自该列表；
  - 首版只显示/使用 `json`。
- 输入插件 jar 上传 UI 不是 P0 必需；P0 允许运维把 jar 放入目录后重启。后续可复用 JDBC 驱动的上传/文件校验机制。

### 8.5 Endpoint 解析流程

```
POST /api/ingest/{endpointCode}
  Authorization: Bearer <ingest token>
  Content-Type: application/json | multipart/form-data
        │
        ▼
IngestTokenInterceptor：token → endpoint（并核对 code）
        │
        ▼
InputPluginRegistry.get(endpoint.inputPluginCode)
        │
        ▼
IngestInputPlugin.parse(...) → ParsedInput(table, requestId, rows)
        │
        ▼
Writer：table 在 endpoint.allowed_tables 内？列合法？类型转换？
        │
        ▼
目标库事务批量 INSERT；写 ingest_log；返回结果
```

- 请求的 content-type 与插件 descriptor 不匹配：返回 415；
- 目标表字段映射仍由平台上游完成；服务只做列名校验/类型转换。

---

## 9. 配置中心

### 9.1 配置分层

**启动级（application.yml / 环境变量）**

这些配置在数据库连接和 Bean 初始化之前就需要：

- `server.port`
- 元数据库连接（生产 MySQL）
- `app.security.jwt-secret`
- `app.admin.username/password`（默认 admin/admin）
- 存储根路径（建议 `APP_STORAGE_ROOT`）
- 应用 profile

**运行级（`system_config` 表，管理后台可改）**

- 日志保留天数/清理批大小；
- 驱动 jar 目录、输入插件目录（标记 `restartRequired`，修改后需重启；已有文件路径仍在记录中）；
- 上传大小/扩展名限制；
- 写入最大行数、请求体大小；
- 登录失败锁定、注册开关；
- token access/refresh TTL；
- 插件扫描开关；
- 未来 Excel 的文件限制等。

> 敏感密钥（JWT secret、数据库密码、APP_CRYPTO_KEY）只从环境变量/部署密钥读取，不通过后台明文展示。

### 9.2 建议配置项（默认值）

| key | 默认 | 说明 |
|---|---|---|
| `storage.jdbc-driver-dir` | `data/plugins/jdbc` | 上传 JDBC jar 目录（restartRequired） |
| `storage.input-plugin-dir` | `data/plugins/input` | 外部输入插件目录（restartRequired） |
| `driver.upload.max-size-mb` | `50` | 单个 jar 上限 |
| `driver.upload.allowed-ext` | `jar` | 允许扩展名 |
| `log.ingest.retention-days` | `30` | 调用日志保留天数 |
| `log.ingest.cleanup-cron` | `0 30 2 * * *` | 清理调度（可用固定 cron 或启动配置） |
| `log.ingest.cleanup-batch-size` | `1000` | 批量删除大小 |
| `log.audit.retention-days` | `90` | 审计日志保留天数（P1） |
| `ingest.max-rows` | `1000` | 单次写入最大行数 |
| `ingest.max-json-bytes` | `5242880` | JSON 请求体上限 |
| `ingest.max-upload-bytes` | `52428800` | 文件上传上限（Excel 后续使用） |
| `auth.registration.enabled` | `false` | 是否开放注册 |
| `auth.registration.approval-required` | `true` | 注册后是否需管理员启用 |
| `auth.access-token-ttl-minutes` | `120` | JWT 访问 token 时效 |
| `auth.refresh-token-ttl-days` | `7` | refresh token 时效 |
| `auth.login.max-failures` | `5` | 登录失败锁定阈值 |
| `auth.login.lock-minutes` | `15` | 锁定时长 |
| `auth.force-default-password-change` | `true` | admin/admin 首次必须改密 |
| `plugin.input.scan-on-startup` | `true` | 启动扫描输入插件目录 |

### 9.3 配置 API 与 UI

- `GET /api/admin/settings`：按分组返回（敏感值掩码/不返回）；
- `PUT /api/admin/settings`：批量更新；校验类型/范围；标记 restartRequired；
- 管理端“系统设置”页按分组展示：存储、上传、日志、认证、写入限制；
- 每次修改写 `admin_audit_log`（至少记录 key、旧值摘要、新值、操作人、IP）；
- 日志清理：
  - `@EnableScheduling`；每天按 cron 清理 `ingest_log` 超过保留天数的数据；
  - 分批删除，避免长事务/锁表；使用 `(created_at)` 索引；
  - 清理任务最好记录执行结果，管理端可见。

---

## 10. 管理端页面

1. **登录**：用户名/密码；开启注册时显示注册链接；默认账号提示（不展示密码）。
2. **首次登录改密**：`must_change_password` 时强制跳转。
3. **JDBC 驱动**：列表、上传 jar、登记驱动类、启用/停用、删除前检查引用。
4. **数据源**：列表、新增/编辑、驱动选择、JDBC URL、账号密码、连接池参数、测试连接、读取表清单。
5. **接入能力（功能列表）**：展示已注册输入插件（code/名称/版本/来源/Content-Type/是否可用）；首版显示 JSON。
6. **写入端点**：列表、新增/编辑、输入格式下拉（来自功能列表）、数据源、允许表、插件选项、Token 管理（创建/轮换/停用/吊销/显示一次）。
7. **调用日志**：分页、按 endpoint/status/requestId/时间筛选、耗时/错误详情。
8. **系统设置**：分组配置、校验、restartRequired 标记。
9. **用户管理**（P1）：管理员/普通用户列表、启用/禁用、重置密码。

所有管理端 API 走 JWT token；前端 401 时先尝试 refresh，失败后回登录页。

---

## 11. 对外接口约定

### 11.1 认证

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/auth/login` | 登录，返回 access/refresh token |
| POST | `/api/auth/refresh` | 刷新 access token（轮换 refresh） |
| POST | `/api/auth/logout` | 撤销 refresh token，必要时递增 token_version |
| POST | `/api/auth/register` | 注册（受配置开关控制） |
| GET | `/api/auth/me` | 当前用户（需要 token） |
| POST | `/api/auth/change-password` | 修改密码（需要 token） |
| GET | `/api/auth/public-config` | 返回 registrationEnabled 等公开配置 |

### 11.2 管理 API（需要管理端 JWT）

- `GET/POST /api/admin/jdbc-drivers`
- `POST /api/admin/jdbc-drivers/upload`（multipart：file、name、code、driverClass、version）
- `PUT/DELETE /api/admin/jdbc-drivers/{id}`
- `GET/POST /api/admin/datasources`
- `PUT/DELETE /api/admin/datasources/{id}`
- `POST /api/admin/datasources/test`
- `GET /api/admin/datasources/{id}/tables`
- `GET /api/admin/input-plugins`
- `GET/POST /api/admin/endpoints`
- `PUT/DELETE /api/admin/endpoints/{id}`
- `POST /api/admin/endpoints/{id}/tokens`
- `PUT/DELETE /api/admin/tokens/{id}`
- `GET /api/admin/logs`
- `GET/PUT /api/admin/settings`
- 用户管理接口（P1）

### 11.3 写入 API

```http
POST /api/ingest/{endpointCode}
Authorization: Bearer <ingest token>
Content-Type: application/json

{
  "requestId": "run-20261221-0001",
  "table": "ai_score_write",
  "insert_data": [
    {"user_id": 1001, "score": 92.5, "summary": "测试数据"}
  ]
}
```

成功：

```json
{"code":0,"message":"ok","requestId":"run-20261221-0001","table":"AI_SCORE_WRITE","rows":1,"affected":1}
```

错误统一：

```json
{"code":400,"message":"错误原因","requestId":"..."}
```

HTTP 状态：400 参数/格式错误，401 token 无效，403 endpoint/token 禁止/表不允许，404 endpoint 不存在，413 超限，415 Content-Type 与插件不匹配，500 内部错误。

Excel（后续插件）：

```http
POST /api/ingest/{endpointCode}
Authorization: Bearer <ingest token>
Content-Type: multipart/form-data

file=<xlsx 文件>
table=ai_score_write
requestId=run-...
```

- JSON 插件和 Excel 插件都输出公共行数据；
- 目标表必须在 endpoint 的白名单内；
- 写入值全部参数化；表名/列名通过目标库元数据校验；
- 当前只 INSERT，不做函数表达式/原始 SQL。

---

## 12. 日志与清理

- 记录每次有效 token 调用的结果：endpoint、token、输入插件、数据源、表、requestId、行数、影响行数、状态、错误、耗时、文件名等；
- 默认不保存完整请求体/文件内容，避免敏感数据落日志；错误信息截断；
- `ingest_log` 索引：`created_at`、`endpoint_id+created_at`、`request_id`；
- 清理调度每天执行，按配置天数删除；分批删除，单批失败不影响下次；记录最后一次清理时间/数量（可放 settings 或日志表）；
- 管理员日志查询可筛选；可加“清理”手动按钮（仅 ADMIN，二次确认）；
- 审计日志（上传驱动、改配置、改 token、删除数据源）单独表，保留时间可不同。

---

## 13. 安全与风险

1. **JDBC jar 上传 = 任意代码执行**：只允许可信管理员；注册默认关闭；文件存受控目录；限制大小/后缀；生产可由运维预先放置，后台只选择。不要把它当作沙箱。
2. **默认 admin/admin**：强制首次改密；支持环境变量覆盖；生产必须修改；限制登录频率与失败锁定。
3. **注册**：默认关闭；如开启，需注意公网可写风险；可加审批、验证码、IP 白名单。
4. **Token**：JWT secret 只在部署配置/环境变量；refresh token 哈希存储；支持吊销/版本失效；写入端 token 只存哈希；HTTPS。
5. **SQL 安全**：表名白名单；列名从数据库元数据校验；标识符按数据库 quoting；值参数化；禁止执行任意 SQL 字符串或 SQL 模板。
6. **输入文件**：限制上传大小/扩展名/Content-Type；解析库不使用宏/脚本；临时文件及时清理；Excel 需考虑压缩炸弹/Zip 炸弹（POI 限制/大小限制）。
7. **SSRF**：JDBC URL 可让管理员连任意主机；这是管理员配置功能，但生产应限制可连网段/账号权限；数据库账号只授予 INSERT 和必要的 SELECT（列元数据）。
8. **数据源密码**：AES-GCM 加密，主密钥不落库；日志/响应不返回密码；表单留空保留旧密码。
9. **日志**：不记录密码/token/完整请求体；错误信息脱敏。
10. **依赖**：插件 jar 与主程序依赖冲突需注意类加载隔离/版本；定期漏洞扫描。

---

## 14. 非功能与运维

- 生产元数据库 MySQL 8；本地 H2 `MODE=MySQL`，仅开发使用；
- 上传目录和运行数据挂载持久卷；不要存在容器临时层；
- 单实例部署；将来可多实例后 token/refresh 需共享元数据库；
- Hikari 每个数据源连接池参数可配置具体值；数据源停用/删除释放池；
- 驱动类加载器生命周期：版本替换/删除时先关闭使用它的池；
- 读取 schema 元数据需目标数据库账号有 SELECT 权限；
- 请求体/文件大小限制在 Spring multipart 配置 + 应用配置两层校验；
- 健康检查可加 `/api/health` 或 Actuator（不暴露敏感端点）；
- 结构化日志与审计；失败登录/上传/插件加载均记录；
- 数据库备份、插件目录备份；升级前备份元数据库。

---

## 15. 实施阶段与验收

### P0：插件化基础 + 认证 + 配置

1. 认证改造：JWT access + refresh、拦截器、默认 admin/admin（强制改密）、注册开关、写入端 endpoint token；
2. JDBC 驱动管理：上传 jar、登记驱动类、启用/停用；数据源改为 driver + JDBC URL；
3. 输入插件注册表：内置 JSON 插件；`/api/admin/input-plugins` 功能列表；endpoint 关联输入插件；
4. Endpoint/Token 管理（替代现有 data-source 级 API Key 模型）、写入接口；
5. system_config 配置中心 + 日志保留清理调度；
6. 前端页面：登录/改密、驱动、数据源、功能列表、写入端点/token、日志、系统设置；
7. 测试：至少覆盖 token 过期/无效、驱动上传加载、错误表/列、JSON 解析、多行写入、日志清理。

### P1

- Excel 输入插件（multipart 文件）；
- 外部输入插件 jar 扫描加载与管理员刷新；
- 用户管理、注册审批；
- 审计日志、登录限流；
- 幂等表（endpoint + requestId）；
- 可选异步写入与失败重试。

### P2

- 更多输入插件（CSV、Parquet 等）；
- 读取型接口（查询/导出）；
- 多租户/角色权限细粒度；
- 指标监控、告警、分布式部署。

### 验收标准

- 默认首次启动存在 `admin/admin`，登录后强制改密才能操作；
- 无 token / 过期 token / 禁用用户访问管理端 API 返回 401/403；
- 管理端可上传一个 JDBC 驱动 jar，登记驱动类；用其创建数据源并测试连接成功；
- 功能列表显示 JSON；创建 JSON 类型 endpoint、发放写入 token；AI 平台以 `Authorization: Bearer` POST，成功写入并产生日志；
- 错误表/未知列/非法 token 分别返回正确 4xx，且不泄露 SQL/密码；
- 修改日志保留天数并触发清理，超过保留期的日志被删除；
- 修改存储路径/上传限制等配置后行为按 restartRequired 生效；
- 后续新增 Excel 插件 jar 后，功能列表出现 excel，不需要改 IngestService/Writer。

---

## 16. 当前 MVP 到目标的迁移建议

- 用 `jdbc_driver` + `data_source.driver_id` + `data_source.jdbc_url` 取代 `DbType` 枚举和 host/port/name 字段；
  - 内置 MySQL/StarRocks/H2 种子驱动；原数据源数据迁移时补 driver_id、jdbc_url。
- 用 `ingest_endpoint` + `ingest_token` 取代当前 `api_key`（Key 绑定数据源/表）模型；
  - 当前 `POST /api/insert` 可暂时保留兼容适配器，内部解析为默认 JSON endpoint，后续再废弃。
- 认证从 Spring Security 表单/Session 迁移为拦截器 + JWT；移除 `formLogin`、Session 测试；前端从 cookie 改为保存 access/refresh token 并带 `Authorization: Bearer`。
- 默认管理员从当前 `admin/admin123` 改为 `admin/admin`，并加 `must_change_password`。
- `IngestLogRepository` 增加 input_type、token_id、error_code、file_name 等字段；`ingest_log` 清理调度。
- `SecurityConfig`、`ApiKeyService/Repository/Controller`、`DataSourceRegistry` 等按新模型重构；`JdbcInsertWriter` 尽量保留并抽象成公共 Writer。
- 新表通过 Flyway 增量迁移；本地 H2 可清空重建，生产先做备份。

---

## 17. 给实现 AI 的注意事项

1. **先读现有代码与 README**，在当前项目上增量改造；不要改掉现有 API 契约之外的字段映射能力（服务端不做映射）。
2. Java 17、Spring Boot 4.2.1、Jackson 3（`tools.jackson`）、Spring Security 7；Maven Wrapper 固定在 3.9.16，IDEA 使用自带 Maven。
3. 表/列写入安全：只用配置白名单 + JDBC 元数据校验 + 参数化；不新增任意 SQL 能力。
4. 上传文件（JDBC jar/插件 jar/Excel）必须路径安全、大小限制、哈希、清理临时文件；不要放在 web 静态目录。
5. 驱动 jar 不要简单依赖 `DriverManager` 全局注册；注意动态类加载器生命周期和连接池关闭。
6. 每完成一个阶段提交小而清晰的 Git commit；测试必须通过；不要一次提交全部重构。
7. 管理端所有改变配置/上传/删除操作写审计日志；不要在日志中输出 token、密码、完整请求体。
8. 系统配置要有类型/范围校验；需要重启的配置在 UI 明确提示。
9. 保持 token/API 的统一错误结构，前端依赖 `code/message`。
10. 如果时间有限，P0 优先保证：认证 token、JDBC 驱动上传、JSON 插件、endpoint/token、配置中心、日志清理；Excel 和外部输入插件放 P1。

---

## 18. 待确认的产品决策

- 注册是否默认开放（推荐默认关闭，仅内网管理员使用）；
- 是否允许管理员后台上传输入插件 jar（推荐 P0 只允许放目录 + 重启；P1 再加 UI 上传）；
- 是否需要 refresh token（本蓝图默认需要）；
- 生产元数据库是否直接使用 MySQL（推荐）；
- 是否需要多用户角色（本蓝图先 ADMIN/USER 两角色）；
- 日志保留默认 30 天、驱动 jar 默认 50MB 上限是否合适。

---

## 附录 A：JSON 插件示例

```json
{
  "requestId": "run-20261221-0001",
  "table": "ai_score_write",
  "insert_data": [
    {"user_id": 1001, "score": 92.5, "summary": "测试数据"}
  ]
}
```

- `insert_data` 可为对象或数组；
- 列名由 JSON key 直接提供，上游已完成映射；
- 行数上限、请求体上限由系统配置控制；
- 目标表必须在 endpoint 的 `allowed_tables` 中。

## 附录 B：输入插件清单响应示例

```json
[
  {
    "code": "json",
    "displayName": "JSON 数据",
    "version": "1.0.0",
    "source": "builtin",
    "contentTypes": ["application/json"],
    "supportsFile": false,
    "enabled": true
  }
]
```

## 附录 C：配置示例（部分）

```yaml
server:
  port: 8999
spring:
  datasource:
    url: jdbc:mysql://127.0.0.1:3306/ingest_meta
    username: ingest
    password: ${DB_PASSWORD}
app:
  security:
    jwt-secret: ${APP_JWT_SECRET}
  admin:
    username: ${APP_ADMIN_USERNAME:admin}
    password: ${APP_ADMIN_PASSWORD:admin}
  storage:
    root: ${APP_STORAGE_ROOT:./data}
```
