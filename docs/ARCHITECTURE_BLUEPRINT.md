# 受控 JDBC 薄执行网关架构蓝图 V1.1

状态：实施基线评审稿（已并入 2026-12-21 评审补录：输入插件绑定 token、工作线程解析、两层并发、无事务写入策略）；仅设计，未编写或修改业务代码。项目：`D:/ai/work_space/deepseek/ai-ingest-gateway`。本文件整体替代 V1.0 及仓库此前 v0.2 蓝图；历史版本仅保留供追溯，不能把多版要求叠加执行。实现契约冻结见 [API_CONTRACT.md](API_CONTRACT.md)，8 步实施计划见 [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md)。

## 顶部变更摘要

- 目标收敛为受控 JDBC 薄执行网关，首版仍交付 JSON 基础 CRUD。
- 删除首版 resource 前置配置、资源别名、字段/行权限和 rowPolicy；这些作为 P1 可选扩展，不是开工依赖。
- 权限改为 token 绑定数据源、允许表、允许操作和 `input_plugin_code`；请求显式携带 operation/table；endpoint 仅作为可选配置模板，创建 token 时复制配置，运行时以 token 为准。
- 准入前只检查请求头/token/Content-Type，并按实际读取字节有界接收原始请求体；JSON 解析、operation/table 授权和元数据校验在工作线程内执行；队列同时限制任务数和请求体总字节，接收阶段有独立的并发/内存预算。
- 条件简化为非嵌套 AND 的 eq/in/isNull/isNotNull，不接受原始 SQL、复杂 AST；UPDATE/DELETE 要求非空条件，不再强制主键单行定位。
- 基础标准 SQL 不要求内置方言认证；元数据负责真实标识符/类型验证，高级能力单独探测和声明。
- 首版取消请求状态持久化、幂等状态机、UNKNOWN 人工核对页面和复杂迁移编排；保留明确的提交结果不确定错误与禁止盲目重试说明。
- 新增全局执行并发10、每数据源默认5、有界等待100、排队超时30秒；单数据源默认最多执行5个，工作线程等待连接也计入执行并发；管理 API 不进入数据执行池；采用 DeferredResult 异步等待。
- 明确线程池、Tomcat、Hikari、单源并发、数据库锁各自边界；默认没有 JVM 表锁。
- 新增数据源写入策略：`REQUIRE_TRANSACTION`（默认）和 `ALLOW_NON_TRANSACTIONAL`（管理员显式启用）；后者每请求只允许一条 DML，拒绝多行 INSERT，响应和日志标记 `transactional:false`，不承诺请求原子性。
- 输入插件由 token 的 `input_plugin_code` 决定，客户端不能通过请求参数切换；Content-Type 与插件不匹配返回 415。
- 注册接口与页面均实现，由 registration.enabled 默认关闭控制。
- 数据库错误返回脱敏 message、sqlState、vendorCode；服务端保存完整异常链和堆栈，但凭据/完整载荷仍脱敏。

## 1. 业务范围与交付边界

上游 AI 平台负责字段映射、计算、推理和流程编排。网关接收表名、操作和行数据/条件，经认证、授权、真实 JDBC 元数据校验，生成参数化 SQL 并执行，返回结果或错误。服务不建表、不信任客户端 DDL、不承担数据治理、调度或通用业务平台职责。

首版必须交付：登录/注册开关/首次改密；驱动上传与管理；数据源管理和测试；JSON 输入 SPI/注册表/功能列表；token 绑定输入插件（可选 endpoint 配置模板）；基础 CRUD；工作线程解析与有界请求体接收；两层并发准入；写入事务策略（含显式非事务单 DML 模式）；注入防护；配置中心；调用日志/管理审计/保留清理；Vue 页面；旧 `/api/insert` 兼容；部署及验收文档。

P1 可选：Excel、外部输入插件目录加载及后台上传；分页方言适配；复杂条件；字段/行权限；乐观锁专门配置；强幂等；多实例全局并发治理。没有明确需求不自动实施。

不提供任意 SQL、DDL、JOIN、函数表达式、存储过程、跨库事务、脚本执行、客户端建表；不承诺任意 JDBC 数据库都支持所有操作。驱动可连接且实际数据库支持标准操作时直接执行，无需先注册专门方言。

## 2. 技术选择与关键决策

沿用现有仓库声明的 Java17、Spring Boot、Vue3/Vite/Element Plus、Maven Wrapper。V1.0读取到 POM 声明 Boot4.2.1，但没有执行构建；实施者先核实依赖、实际 API 和测试基线，不凭蓝图猜测版本兼容性。

数据面使用 Spring JDBC/JdbcTemplate 或 NamedParameterJdbcTemplate + HikariCP + 小型动态 SQL 生成器。标识符必须在元数据验证后生成，值必须参数化。

MyBatis 不作为数据面组件：动态表/列不能用参数占位符绑定，常规 MyBatis 写法需 `${}` 原文替换；多数据源下每源配置 SqlSessionFactory 增加生命周期负担；MyBatis 本身不会提供额外的元数据/权限验证。选择 JDBC 不会自动消除注入风险，验证规则仍必须实现。管理端固定表可选 MyBatis，首版不强制，不围绕它设计目标库。

| 决策 | 选择与理由 | 代价/替代方案 |
|---|---|---|
| ADR11 薄单体 | 一个后端、一套元数据库；模块分包 | 无独立扩缩容，避免微服务成本 |
| ADR12 直接表请求 | token表白名单+元数据验证 | 首版没有字段/行隔离，授权账号需配合数据库最小权限 |
| ADR13 基础SQL通用 | 元数据引用标识符、类型绑定 | 数据库不支持时返回能力或目标错误，不伪装兼容 |
| ADR14 异步有界执行 | DeferredResult+独立有界执行器 | 需处理超时/取消竞态和异步上下文 |
| ADR15 数据库负责竞争 | 不默认加JVM表锁 | 同行争用仍可能锁等待或死锁 |
| ADR16 无首版强幂等 | requestId仅追踪 | 调用方承担重试判断，提交中断可能结果不确定 |
| ADR17 输入插件绑定token | token保存input_plugin_code；endpoint可选作配置模板，创token时复制 | 客户端不能切换插件；修改模板不自动改变已发token |
| ADR18 工作线程解析 | 准入前只做认证/请求头/Content-Type和有界原文接收；JSON解析、operation/table授权在工作线程 | 接收阶段要有独立并发/内存预算；格式错误可能排队后才返回 |
| ADR19 两层并发 | 全局默认10、每数据源默认5；等待连接的任务计入执行并发 | 单数据源默认用不满全局；单源部署需同时调高单源并发和Hikari max |
| ADR20 写入事务策略 | REQUIRE_TRANSACTION默认；ALLOW_NON_TRANSACTIONAL需管理员显式启用，且每请求仅一条DML | 非事务模式无回滚/原子性保证；响应和日志标记transactional:false |

## 3. 总体架构与模块

```mermaid
flowchart TD
  AI[AI平台 HTTP节点] --> ENTRY[数据入口 /api/v1/data]
  ENTRY --> AUTH[token初检/输入插件/Content-Type]
  AUTH --> INTAKE[接收阶段: 有界并发/内存读取原始请求体]
  INTAKE --> QUEUE[准入排队: 任务数+请求体字节数]
  QUEUE --> WORK[数据执行线程]
  WORK --> PARSE[工作线程解析JSON/operation/table/条件/元数据校验]
  PARSE --> META[真实元数据/列和类型校验]
  META --> SQL[标准SQL生成/参数绑定]
  SQL --> POOL[Hikari目标连接]
  POOL --> DB[(业务数据库)]
  WORK --> LOG[调用日志]
  UI[Vue后台] --> ADMIN[管理拦截器/API]
  ADMIN --> CONTROL[驱动/数据源/token/插件/配置]
  CONTROL --> STORE[(元数据库)]
  LOG --> STORE
```

包职责：auth、driver、datasource、metadata、input、data、concurrency、config、audit、common。控制器不拼 SQL；输入插件不拿目标连接；执行器不处理登录。一个进程部署，生产元数据库 MySQL，H2仅开发；Flyway管理固定元数据表。

链路：token/请求头/Content-Type初检→按实际读取字节有界接收原始请求体→有界准入（任务数+请求体字节）→工作线程重查撤销/配置状态→JSON解析与operation/table/条件校验→真实元数据校验→取执行连接→执行/事务→结果限制→日志→响应。元数据缓存未命中只在获准执行后取短连接，不在等待队列中占连接；排队期间不持有JDBC连接。

客户端断开、排队过期、停机取消和任务启动必须原子竞争；只有成功取得“开始执行权”的任务可访问目标库。排队任务不自动沿用已撤销token权限。

## 4. 权限、认证与注册

数据token保存 data_source_id、allowed_tables、allowed_operations、input_plugin_code、enabled、expires_at；明文只创建/轮换时展示一次，随机生成，只存哈希及前缀。`input_plugin_code` 默认 `json`；服务在认证后按 token 选择输入插件，客户端不能通过请求参数切换插件。Content-Type 与所选插件不匹配返回 415 UNSUPPORTED_MEDIA_TYPE。token不能切换数据源。表白名单保存 catalog/schema/table 的规范对象，不使用任意匹配通配符；请求字符串只解析为合法表标识，不作为SQL片段。

请求可用简单 table，schema/catalog需要时使用独立可选字段；同名表歧义返回400。白名单和真实元数据必须定位同一物理对象，大小写遵守驱动元数据规则，不能一律小写造成越权。endpoint 仅作为可选的配置模板：创建 token 时从 endpoint 复制输入插件、数据源、允许表和允许操作等配置，token 可独立编辑并保存 `source_endpoint_template_id` 以便审计；运行期只以 token 配置为准，修改 endpoint 不自动改变已发 token。不要求建立 endpoint/resource 才能发 token。输入插件的支持操作必须覆盖 token 的允许操作；不满足时创建或更新 token 返回 400。

首版没有字段/行授权，所有允许表内的真实普通列在类型可处理时可用；数据库账号按实际需要授予 SELECT/INSERT/UPDATE/DELETE，禁止DDL及高权限。此限制在管理界面明确提示。

管理端使用 Spring HandlerInterceptor + TokenService；JWT access默认30分钟，随机refresh默认7天；校验角色、用户启停、token_version；管理API仅ADMIN可写。清除旧formLogin/Session冲突。令牌库、密码哈希、凭据加密复用成熟实现，密钥仅部署注入。

refresh以HttpOnly/Secure/SameSite cookie保存，access在浏览器内存；refresh/logout校验Origin和CSRF；开发HTTP例外只在dev配置。刷新事务内单次消费并轮换；密码修改、账号停用、强制下线撤销刷新令牌并使旧access失效。异步线程显式传递不可变用户/token上下文，不依赖请求线程ThreadLocal；完成后清理。

空库创建默认admin/admin并强制首次改密；生产用环境变量覆盖；旧库升级不重置现有密码。首次改密前只允许me、改密、logout。

注册必须实现：`GET /api/auth/public-config` 返回 registrationEnabled；前端登录页仅在true时展示注册链接，`/register`页面在false时显示“注册未开放”并禁止提交；`POST /api/auth/register`在false时返回403 REGISTRATION_DISABLED。true时验证用户名唯一/密码要求，新用户为USER，无管理配置和数据调用权限。默认false；已注册用户的登录不因注册关闭而关闭。

## 5. 数据模型与控制面

固定表建议如下；可复用现有表，避免为了命名整库重写。id API序列化为字符串，时间UTC。编辑配置用version防止覆盖，冲突409。

| 表 | 核心内容 |
|---|---|
| sys_user | username唯一、password_hash、role、enabled、must_change_password、token_version |
| user_refresh_token | user_id、token_hash唯一、family_id、到期/消费/撤销时间 |
| plugin_file | 原名、受控路径、大小、哈希、上传者、状态 |
| jdbc_driver | code、driver_class、file_id、builtin、enabled、版本 |
| data_source | driver_id、jdbc_url、账号、加密密码、池参数、write_policy（REQUIRE_TRANSACTION/ALLOW_NON_TRANSACTIONAL）、可选能力声明、时区、enabled、version |
| endpoint_template | 可选的token配置模板：code、name、data_source_id、input_plugin_code、允许表JSON、允许操作JSON、默认限额、启停、version |
| api_token | data_source_id、input_plugin_code、name、哈希/前缀、允许表JSON、允许操作JSON、期限、启停、撤销、source_endpoint_template_id（可选） |
| system_config | key/value/type、描述、restart_required、version、updated_by |
| data_call_log | traceId/requestId、tokenId、数据源、物理表、operation、状态、输入/返回/影响数量、transactional、排队/执行耗时、sqlState/vendorCode、脱敏错误、时间 |
| admin_audit_log | 操作者、动作、对象、脱敏变更摘要、结果、时间 |
| cleanup_run | 清理开始/结束、数量、状态、安全错误 |

不新增resource、rowPolicy和request_execution表；新增可选的endpoint_template，仅作为创建token的配置模板，运行时不读取。日志索引(created_at,id)、(request_id)、(data_source_id,created_at)；token_hash唯一。删除驱动检查数据源引用，删除数据源检查token引用，返回409；撤销token保留记录。日志保留对象名称快照，不随配置删除级联丢失。

控制面API：登录/refresh/logout/改密/注册/me/public-config；`/api/admin/jdbc-drivers`列表/详情/新增/编辑/删除，`/upload`上传；`/datasources` CRUD、`/test`测试、`/{id}/tables`及表列元数据；`/tokens` CRUD/rotate（DELETE是撤销）；`/endpoint-templates`可选CRUD；`/input-plugins`功能列表；`/settings` GET/PUT；`/logs`、`/audit-logs`、`/cleanup-runs` GET；用户列表/启停/重置密码。列表默认20最大100，排序过滤白名单。

页面必须对应：登录、注册、首次改密、驱动、数据源/连接测试/表列浏览/write_policy、token（输入插件、允许表与操作、可选模板）、可选endpoint模板、输入功能列表、设置、调用日志、审计、用户。删除检查引用，token一次展示；密码修改显式KEEP/REPLACE，列表不返回密文或明文。

## 6. 基础CRUD契约

统一 `POST /api/v1/data`。理由：单一路由便于HTTP节点配置，版本隔离旧数值响应；operation显式决定动作，POST可传结构化查询条件，不强制每操作建端点。`Authorization: Bearer <data token>`，JSON；requestId可选，仅追踪，同ID不去重。

### INSERT

```json
{"requestId":"run-1","operation":"INSERT","table":"ai_score","rows":[{"user_id":"1001","score":"92.5","summary":"测试"}]}
```

```json
{"code":"OK","message":"ok","traceId":"t1","requestId":"run-1","data":{"operation":"INSERT","table":"ai_score","inputRows":1,"affectedRows":1,"transactional":true}}
```

rows非空数组，最多1000，首版同字段集合；可空null与省略列使用默认值严格区分；生成列/未知列拒绝；检查必填列。默认事务模式下，一个请求一个目标事务，全成或全回滚；`ALLOW_NON_TRANSACTIONAL` 模式下每请求只允许单行 INSERT，且不承诺回滚/原子性。不做upsert。批处理无法确定影响数时 affectedRows=null、affectedRowsReliable=false，不虚报。写响应中的 `transactional` 反映实际执行是否在事务保证下完成。

### SELECT

```json
{"operation":"SELECT","table":"ai_score","columns":["user_id","score"],"where":[{"column":"user_id","op":"in","values":["1001","1002"]}],"limit":100}
```

```json
{"code":"OK","message":"ok","traceId":"t2","requestId":"generated-2","data":{"operation":"SELECT","table":"ai_score","rows":[{"user_id":"1001","score":"92.5"}],"returnedRows":1,"truncated":false}}
```

columns必填非空，不接受`*`、函数、表达式。where可省略；limit默认100最大1000，读取limit+1判定truncated并仅返回limit行。通过JDBC setMaxRows和应用读取上限双重约束，不宣称数据库一定能避免全扫描。首版无offset/page/count/sort；返回顺序无保证。需要真正分页/排序时P1增加能力适配，提交这些未支持参数返回400 UNSUPPORTED_PARAMETER，不能静默忽略。

### UPDATE

```json
{"operation":"UPDATE","table":"ai_score","values":{"score":"95"},"where":[{"column":"user_id","op":"eq","value":"1001"}]}
```

```json
{"code":"OK","message":"ok","traceId":"t3","requestId":"generated-3","data":{"operation":"UPDATE","table":"ai_score","affectedRows":1,"affectedRowsReliable":true,"transactional":true}}
```

values非空，只允许真实可写列，生成列拒绝；首版拒绝修改真实主键列以降低风险。where必须非空，支持条件批量操作，不要求完整主键；0行影响正常返回OK。驱动返回值未变更/匹配行数的差异写入数据源说明，不统一伪造matchedRows。

### DELETE

```json
{"operation":"DELETE","table":"ai_score","where":[{"column":"user_id","op":"eq","value":"1001"}]}
```

```json
{"code":"OK","message":"ok","traceId":"t4","requestId":"generated-4","data":{"operation":"DELETE","table":"ai_score","affectedRows":1,"affectedRowsReliable":true,"transactional":true}}
```

物理删除；非空where必需。首版没有自动软删，没有expectedAffectedRows/行数预检查平台。非空条件仍可能匹配大量行，管理员必须明确允许表及数据库权限；不能声称非空条件等于单行安全。

### 简单where规则

where为非空叶子数组时所有项AND连接；支持eq(value)、in(values非空)、isNull、isNotNull；UPDATE/DELETE不接受缺失、null、空数组；SELECT允许缺失或空数组表示无筛选。eq不允许null，in不允许空/null元素。最多20项，每个in最多100值，总参数≤500；所有列按真实元数据验证。拒绝原始字符串where、OR/NOT/嵌套、函数、SQL片段及未知op。客户端列清单仅选择提示，不定义列或类型。

绑定按真实JDBC类型转换，数值检查范围/精度，时间按数据源时区；大整数/DECIMAL结果用字符串避免精度丢失。首版复杂/二进制/LOB类型明确返回422 TYPE_UNSUPPORTED，不直接序列化JDBC对象。

## 7. 元数据、通用SQL和能力边界

用DatabaseMetaData获取表、列、类型、主键、标识符引用符及大小写规则。请求catalog/schema/table按独立段定位真实对象，禁止直接拼接客户端路径。没有有效引用符时，仅对元数据验证通过且符合严格简单标识符规则的名称生成SQL；需要引用的特殊名返回422 IDENTIFIER_UNSUPPORTED。

生成标准 INSERT INTO、SELECT列 FROM、UPDATE SET WHERE、DELETE FROM WHERE；所有值占位绑定，表列只能来自已验证元数据。不要求为任意已登记驱动先开发方言。缓存默认60秒，按数据源配置版本分区；表变化失效并返回422 SCHEMA_CHANGED，不悄悄扩大权限。

| 能力 | 首版处理 |
|---|---|
| 标准CRUD | 验证后直接执行；数据库不接受标准语法时返回脱敏TARGET_SQL_ERROR，不虚构支持 |
| 事务 | 默认 `REQUIRE_TRANSACTION`：写操作检查 supportsTransactions 及实际表/引擎的事务保证，不确定时返回 422 TRANSACTION_UNSUPPORTED；管理员可显式设置 `ALLOW_NON_TRANSACTIONAL`，允许数据库支持的基础单 DML 写入，但不承诺回滚/请求原子性；SELECT 不依赖事务支持 |
| 批处理 | 驱动不支持batch时同事务逐条INSERT；无事务时拒绝多行写，不伪装原子 |
| 可靠计数 | 无法保证则null/false；需要计数保证的后续功能返回422 AFFECTED_ROWS_UNSUPPORTED |
| 分页/行锁SQL | 首版不自动生成；请求高级能力返回422 CAPABILITY_UNSUPPORTED或未支持参数400 |
| 语句取消/超时 | 尽力使用驱动timeout/cancel，配socket timeout；无法保证立即终止，不能把HTTP超时当回滚成功 |

高级能力按探测结果及受控管理员声明记录，不建立“必须先内置认证才准CRUD”的门槛；声明不能使数据库实际不支持的事务凭空可用。没有事务保证的写操作默认拒绝（`REQUIRE_TRANSACTION`），而不是默默降级 autoCommit；仅当管理员在数据源上显式选择 `ALLOW_NON_TRANSACTIONAL` 且确认风险后，才允许该数据源的基础写入，并必须按非事务模式限制单请求 DML 数量、在响应/日志标记 `transactional:false`。这是原子性策略声明，不是方言认证；不能仅凭 JDBC 的 supportsTransactions 认定具体表/引擎一定支持事务。

## 8. 并发准入、队列与线程

### 8.1 全局有界模型

数据执行最大并发默认10；等待任务总容量默认100；排队期限默认30秒；队列同时限制任务数和原始请求体总字节（排队总预算默认64MiB，单请求体默认5MiB）。所有数据入口（含兼容入口）共用同一准入，管理API不进入。队列满立即429 DATA_QUEUE_FULL；等待超时429 DATA_QUEUE_TIMEOUT；均返回Retry-After，默认1秒/可配置。客户端实际重试须结合操作与是否开始执行，不能无条件重放变更。

推荐 DeferredResult + 有界调度器/ThreadPoolExecutor等价实现。Tomcat只在准入前检查请求头/token/Content-Type、按实际读取字节有界接收原始请求体并提交异步任务，返回DeferredResult后释放请求线程；完整JSON解析、operation/table授权、条件与元数据校验都在工作线程（线程名前缀 `data-exec-`）中执行，完成后异步dispatch响应。禁止commonPool、无界executor、CallerRunsPolicy把数据执行回退到Tomcat线程。

线程池解决容量和等待，不解决同行竞争。若改用请求线程submit后Future.get，排队请求仍占Tomcat线程，必须重新核算Tomcat maxThreads和管理预留容量；首版推荐方案不采用此模式。

接收阶段必须有独立的有界并发与内存预算（配置项 `data.intake.max-concurrent` / `data.intake.memory-mb`），按实际读取字节计量，不能只信 Content-Length；达到单请求或总接收预算返回 413/429。读取完成只把有界的原始请求体放入队列，不在 Tomcat 线程做完整 JSON 解析；队列同时限制任务数、请求体字节数和排队内存，任一达到上限都拒绝。准入后在工作线程内解析 JSON，再校验 operation/table/条件/元数据；格式错误可能排队后才返回，这是明确取舍。禁止为了排队把请求体无界缓存。简单 token/Content-Type 检查在提交前进行，数据库元数据访问在获准执行后。

### 8.2 单源并发与连接池对齐

全局10、每数据源默认5、每目标Hikari max默认5/min0；元数据库池独立默认5。单源并发≤该源Hikari最大值；所有源实际执行并发之和≤全局10。只有一个数据源时默认最多同时执行5个，其余排队；两个数据源各执行5个时可同时用满全局10；更多数据源共享全局10。单源默认不保证用满全局容量；单源部署可把该源并发和 Hikari max 一起调到10。连接仅在执行时获取，排队不持有目标JDBC或元数据连接；工作线程中等待连接的任务也计入执行并发。

采用有界公平调度：等待队列总数100，调度器在空闲执行槽存在且相应数据源许可可用时取任务；饱和数据源的任务不占worker等待许可，允许其他源进展；同源尽量FIFO，不承诺全局严格FIFO。必须避免先取全局worker再无限等单源信号量造成队头阻塞。简单ThreadPoolExecutor若不能满足此规则，需增加有界源准入调度，不得另建无界二级队列。

连接获取超时默认3秒，语句10秒；执行预算15秒，与排队30秒分开计时。HTTP异步总超时建议50秒（30+15+响应余量），反向代理超时更长。客户端断开时未开始任务取消并移出队列；已开始任务尽力取消，提交结果可能不确定。

Tomcat maxThreads初始建议100，连接/accept队列和入口速率同样有界；异步请求仍占连接、内存和部分容器资源。管理不共享数据执行池并不代表绝对资源隔离：共享CPU、Tomcat和元数据库仍可能受影响，需通过负载验收。必要时后续独立管理连接器/实例，不伪称已隔离。

### 8.3 配置变更与优雅停机

并发数、单源许可、排队超时支持在线变更：降低并发不终止在途请求，新启动数受新上限控制，待自然回落；增加在硬上限内立即生效。排队超时按入队快照计算，不追溯修改。队列容量/内存预算、Tomcat参数首版重启生效，UI标记清楚；不得无损动态缩队列的假承诺。

Hikari max变更受单源并发校验；若更换池，旧池停止新租约，完成在途后关闭，禁止中途换连接。数据源停用后取消未开始任务，新请求503，执行中的事务自然收尾。

停机先停止数据准入，新请求503 SERVICE_DRAINING；未开始队列任务返回503并释放引用；等待在途最多30秒，随后尽力cancel/关闭，记录无法确认提交结果；不宣称强制关闭等于回滚。管理停机阶段可读健康/状态但不得继续变更执行配置。容器终止宽限期必须大于drain预算。

指标：全局/单源active、intake_active/intake_memory、queue_size、queue_wait_ms、queue_memory、rejected_total（intake/queue full/timeout/memory）、executed_total、execution_ms、连接活跃/等待、lock_timeout/deadlock、cancel、shutdown剩余任务。标签不使用requestId或SQL。

## 9. 同表并发、事务与锁

默认不加JVM级表锁。INSERT并发交给数据库事务、唯一约束和索引；同表插入不被Java全局表锁串行化，重复键按目标错误返回。`ALLOW_NON_TRANSACTIONAL` 模式下只允许单行 INSERT；数据库仍负责单条语句和约束行为，但网关不承诺跨语句或跨请求原子性。

默认事务模式下，UPDATE/DELETE按结构化条件在事务内执行，数据库行锁/锁等待决定竞争；不预先COUNT再跨事务修改。条件更新可携带已知版本字段eq，例如where=[id eq,version eq]并在values显式写入新version，影响0行可由业务判冲突；首版不自动识别/递增版本，也不把所有0行都判409。非事务模式只允许一次条件 UPDATE/DELETE，没有回滚保证，条件仍可能影响多行。

若业务需读改写保护，优先数据库乐观锁或受支持的SELECT FOR UPDATE；首版API不提供跨HTTP事务或通用读改写锁。此类需求P1专门设计，不能用synchronized/ReentrantLock假装数据库一致性。

应用表级锁仅P1单实例按需串行化/限流选项，不能跨实例、不是正确性保证。多实例共用目标库时同行正确性仍由数据库约束/事务保证；本地并发10是每实例上限，并非集群总上限。需要全局限流/串行化时使用数据库能力或另行设计，否则明确不支持该保证。

### 9.1 数据源写入策略

| 策略 | 行为 |
|---|---|
| `REQUIRE_TRANSACTION`（默认） | 无法确认事务保证时拒绝写入，返回 422 `TRANSACTION_UNSUPPORTED` |
| `ALLOW_NON_TRANSACTIONAL`（管理员显式启用） | 允许数据库支持的基础写入，但不承诺回滚或请求原子性 |

- 非事务模式首版每请求只允许一条 DML：单行 INSERT，或一次条件 UPDATE/DELETE；拒绝多行 INSERT，返回 422 `ATOMIC_BATCH_UNSUPPORTED`。条件 UPDATE/DELETE 仍可能影响多行，不能因此宣称原子。
- 非事务模式响应和日志必须标记 `transactional:false`；发生中断/超时时明确提示可能部分生效或结果不确定，网关不自动重试。
- 管理员在数据源上启用该模式时必须显式确认风险；不能仅凭 JDBC 的 supportsTransactions 判断具体表/引擎一定支持事务。
- 事务模式每请求一个目标本地事务，异常 rollback；commit 网络中断或超时可能结果不确定，返回 503 `TARGET_RESULT_UNCERTAIN`（可返回时），服务端完整记录 trace。
- 首版不建请求状态机/人工核对UI，requestId不防重，网关不自动重试写操作。客户端应通过业务唯一键/查询核实后决定重试；SELECT可按策略重试。目标提交与日志写入不原子，日志失败不谎称目标写入回滚。

## 10. 驱动、输入插件与生命周期

驱动上传仅ADMIN：限制50MiB、jar扩展与归档结构、服务端随机文件名、哈希、受控路径、禁止路径穿越与静态目录、临时文件补偿清理；加载检查Driver接口。JAR执行等价代码执行，校验不是沙箱，必须可信来源；JDBC URL也可访问网络，部署限制网段与数据库账号权限。

每版本受控类加载器，避免DriverManager全局泄漏；删除/替换先排空关联池，释放连接与加载器；被引用驱动不允许删除。配置更新先验证新连接，再发布，失败保留旧配置；数据源密码加密，主密钥外置，错误/响应不回显。

InputPlugin SPI保留descriptor与parse：descriptor含code/version/contentTypes/operations/source，parse只把受限输入转为DataRequest，不执行SQL/授权/字段映射。InputPluginRegistry提供功能列表，JSON是首版唯一内置实现并支持四操作。运行期由认证后的 token.input_plugin_code 选择插件，客户端不能通过请求参数切换；Content-Type 必须与插件匹配（否则415），插件支持的operations必须覆盖token允许操作，创建/更新token时校验。

`GET /api/admin/input-plugins`返回列表，后台展示已安装能力；不能展示尚未安装的Excel为可用。首版无外部输入插件jar后台上传，也不扫描外部目录。P1先实现独立SPI API包、版本检查、ServiceLoader目录加载：运维放受控目录+重启；之后可增后台上传入口，仍按可信代码处理。JDBC驱动上传与输入插件上传是不同功能，页面不可混淆。

## 11. 错误、日志与脱敏

```json
{"code":"TARGET_CONSTRAINT_VIOLATION","message":"目标数据库约束冲突：重复键值已隐藏","traceId":"t5","requestId":"run-5","sqlState":"23000","vendorCode":1062}
```

| HTTP | code | 场景 |
|---|---|---|
| 400 | VALIDATION_ERROR/WHERE_REQUIRED/UNKNOWN_COLUMN | 非法请求、缺条件、未知字段 |
| 401/403 | UNAUTHENTICATED/FORBIDDEN/REGISTRATION_DISABLED | 认证/授权/关闭注册 |
| 409 | VERSION_CONFLICT/TARGET_CONSTRAINT_VIOLATION/TARGET_DEADLOCK | 管理版本、约束、数据库死锁 |
| 413/415 | PAYLOAD_TOO_LARGE/UNSUPPORTED_MEDIA_TYPE | 大小或格式 |
| 422 | TRANSACTION_UNSUPPORTED/ATOMIC_BATCH_UNSUPPORTED/TYPE_UNSUPPORTED/CAPABILITY_UNSUPPORTED | 能力无法提供 |
| 429 | DATA_INTAKE_BUSY/DATA_INTAKE_MEMORY_LIMIT/DATA_QUEUE_FULL/DATA_QUEUE_TIMEOUT/DATA_QUEUE_MEMORY_LIMIT | 接收/准入失败，附Retry-After |
| 502 | TARGET_SQL_ERROR | 其他数据库执行错误 |
| 503 | DATASOURCE_UNAVAILABLE/CONNECTION_POOL_TIMEOUT/SERVICE_DRAINING/TARGET_RESULT_UNCERTAIN | 不可用/容量/不确定提交 |
| 504 | TARGET_TIMEOUT/TARGET_LOCK_TIMEOUT | 执行或数据库锁等待超时 |
| 500 | INTERNAL_ERROR | 非预期服务错误 |

sqlState/vendorCode来自根SQLException，非数据库错误为null；根据SQLState与已知驱动错误映射，未知错误不猜具体原因。message保留可读数据库诊断但过滤值、SQL片段、URL和凭据；不能直接输出getMessage。未知格式采用安全概括并提示traceId，保留sqlState/vendorCode。

“完整错误”写受访问控制的服务端诊断日志：异常类型、完整异常链、堆栈、sqlState/vendorCode、traceId；其中密码/token/连接串敏感字段及驱动异常附带的完整SQL/载荷仍须清洗，禁止以完整错误为由泄露秘密。审计表存安全摘要，不把原始堆栈返回后台普通列表。

调用日志默认不存完整请求或结果；记录排队失败/耗时、接收/解析选项、执行结果、数量、是否事务保证（transactional）、事务模式/非事务模式。有效token请求的拒绝可记录受限摘要；无效token日志限流采样。保留清理分批执行，任务失败不影响下轮；日志失败告警，不能更改已提交业务结果。

## 12. 配置清单

启动配置：元数据库与密钥、storage.root、端口/profile、生产初始凭据、可信代理。运行设置仅白名单key，类型/范围校验后版本化发布；敏感值不进入UI。

| 配置 | 默认 | 生效 |
|---|---|---|
| auth.registration.enabled | false | 即时影响接口与页面 |
| auth.access-ttl-minutes/refresh-ttl-days | 30/7 | 新令牌 |
| auth.login.max-failures/lock-minutes | 5/15 | 即时 |
| data.execution.max-concurrency（新增） | 10 | 动态，范围1–100 |
| data.execution.queue-capacity（新增） | 100 | 重启，范围0–1000；0表示不排队 |
| data.execution.queue-timeout-seconds（新增） | 30 | 新入队，范围1–120 |
| data.execution.queue-memory-mb（新增；排队原始请求体总字节预算） | 64 | 重启 |
| data.intake.max-concurrent（新增；接收请求体并发） | 20 | 动态，新请求；范围1–100 |
| data.intake.memory-mb（新增；接收阶段原始请求体内存预算） | 64 | 重启 |
| data.execution.retry-after-seconds（新增） | 1 | 即时 |
| datasource.default-concurrency（新增） | 5 | 新数据源；现有逐源编辑 |
| datasource.pool-max/pool-min | 5/0 | 按源校验并安全更新 |
| datasource.connection-timeout-ms | 3000 | 新池或安全更新 |
| data.statement-timeout-seconds | 10 | 新执行 |
| data.execution-budget-seconds（新增） | 15 | 新执行；非强制回滚保证 |
| server.async-timeout-seconds（新增） | 50 | 重启 |
| server.tomcat.max-threads（新增设计项） | 100 | 映射实际版本配置，重启 |
| data.shutdown-drain-seconds（新增） | 30 | 新停机流程 |
| data.max-json-bytes/max-insert-rows | 5242880/1000 | 新请求，代理与容器硬限制对齐 |
| data.select.default-limit/max-limit/max-response-bytes | 100/1000/5242880 | 新请求 |
| metadata.cache-ttl-seconds | 60 | 新缓存 |
| driver.upload.max-size-mb | 50 | 与multipart/代理限制对齐 |
| log.call.retention-days/audit.retention-days | 30/90 | 下次清理 |
| cleanup.batch-size/schedule | 1000/UTC02:30 | 批量动态、调度首版重启 |
| storage.jdbc-dir | root下plugins/jdbc | 重启，不自动搬文件 |

首版移除request.retention-days、resource/rowPolicy配置、强幂等/核对设置。单源并发、全局并发、Hikari和内存限额必须交叉校验。执行预算≤HTTP总预算−排队预算−响应余量；超时数值不是终止数据库的保证。数据源 `write_policy` 默认 `REQUIRE_TRANSACTION`，只能逐源由管理员显式改为 `ALLOW_NON_TRANSACTIONAL`，切换时强制风险确认，不提供全局默认放开非事务模式。

## 13. 运维、兼容与简单迁移

单实例作为首版推荐部署，HTTPS代理、持久化目录、独立目标库最小权限账号。live检查进程，ready检查元数据库和必需组件，目标库健康按源单独展示。备份元数据库/插件目录/密钥并做恢复演练；目标业务库备份由其运维负责。

保留POST `/api/insert`、X-API-Key、insert_data对象/数组与旧数值code响应；内部适配INSERT，进入同一有界队列、授权和元数据路径。历史key迁移/沿用其数据源和表范围，允许操作仅INSERT；哈希不能还原明文，算法变化需重发。旧requestId继续仅追踪。

迁移只做必要增量：备份→核对Flyway历史→新增/扩展token允许操作、驱动及配置字段→回填旧配置→兼容测试。禁止修改已执行迁移、生产清库、无授权改目标库DDL；不引入expand/backfill/switch整套复杂编排作为首版必需。既有账号不重置；回退先验证数据库向后兼容，不承诺任意down migration。

## 14. 实施任务与交付要求

1. 核实现有代码/构建/依赖/旧接口，记录基线；不把旧蓝图当已实现事实。
2. 冻结OpenAPI、DTO、错误映射、基本条件、输入插件绑定、请求体接收/队列和写入策略语义。
3. 管理表必要迁移、登录/注册/改密、token授权（含input_plugin_code与可选endpoint模板）。
4. 驱动生命周期、数据源池、写入策略、元数据与标准SQL执行。
5. JSON输入SPI、四CRUD与兼容适配；token决定插件，JSON在工作线程解析。
6. 两层有界调度（全局/单源）、接收阶段预算、DeferredResult、超时/取消/停机/指标。
7. 管理页面、设置、日志与清理。
8. 集成测试、并发故障测试、部署/恢复说明。

用户调度其他AI时，先冻结契约；并行任务分别负责认证控制面、驱动/执行、并发、前端，公共DTO/迁移编号指定一个集成负责人。每项交付修改列表、真实测试结果、未决问题；本轮仅文档，不执行这些任务。

## 15. 验收矩阵及V1.0变更对照

| 编号 | 场景与期望 | 对V1.0 |
|---|---|---|
| B01 | 空库admin/admin强制改密；旧库密码保留 | 保留A01 |
| B02 | 注册关闭接口403/页面禁止；开启可注册USER；不能获得管理和数据权限 | 明确补齐 |
| B03 | 管理JWT撤销、refresh并发轮换、CSRF、USER越权拒绝 | 保留A02/A03 |
| B04 | jar路径/大小/类验证、可信风险提示、引用删除409、池排空 | 保留A04–A06 |
| B05 | 无resource/端点也能发token；表和操作越权403 | 替换A11/A16 |
| B06 | 四CRUD正常；多行INSERT坏行事务全回滚 | 调整A07–A10 |
| B07 | UPDATE/DELETE空where拒绝；非主键eq/in条件可用；0影响正常 | 取消强制主键限制 |
| B08 | 真实元数据验证；客户端伪列/DDL/SQL条件拒绝；类型精度正确 | 保留A12并简化DSL |
| B09 | 任意登记驱动标准CRUD无需方言认证；默认REQUIRE_TRANSACTION下无法确认事务时422 | 替换A15 |
| B10 | 相同requestId不会被去重；提交中断报不确定且无自动写重试 | 替换A13/A14；取消状态机验收 |
| B11 | SQLState/vendorCode保留，message可读且脱敏，完整诊断仅服务端 | 加强A19 |
| C01 | 10个执行任务占满，第11个排队，不提前获取JDBC连接 | 新增 |
| C02 | 等待队列100满，再提交429+Retry-After；内存预算满同样拒绝 | 新增 |
| C03 | 排队超30秒429并真正移除；与任务启动竞态不会在拒绝后执行 | 新增 |
| C04 | 同表不同键并发INSERT不被JVM表锁串行化；重复键约束错误可读 | 新增 |
| C05 | 两请求同版本条件UPDATE，仅一个匹配；不带版本则遵循DB结果，不承诺防丢更新 | 新增 |
| C06 | DB锁等待/死锁映射504/409；回滚并释放连接，不自动重试写 | 新增 |
| C07 | 连接池耗尽在3秒预算内失败；排队不持连接；单源≤5且不饿死其他源 | 新增 |
| C08 | 数据池满仍可管理登录/查设置；Tomcat无数据执行回退；记录p95与资源 | 新增 |
| C09 | 并发10降5不杀在途，新任务等回落；增加生效；队列参数提示重启 | 新增 |
| C10 | 停机拒新、取消队列、在途drain；超限可取消但不谎报回滚 | 新增 |
| C11 | 双实例验证本地上限分别生效；DB约束跨实例有效；不存在JVM锁跨实例承诺 | 新增边界验证 |
| C12 | 客户端断开/异步超时/撤销token后排队启动，不泄漏任务/上下文或越权 | 新增 |
| B12 | 元数据缓存失效、配置版本冲突、日志清理、备份恢复 | 保留A18/A20 |
| B13 | 旧insert对象/数组、旧数值响应兼容且共享并发准入 | 保留A21 |
| B14 | 前端登录→驱动→数据源→token→四CRUD→日志全旅程 | 简化A22 |
| B15 | token绑定input_plugin_code；客户端参数不能切换插件；Content-Type不匹配415；插件支持操作未覆盖token允许操作时创建/更新拒绝 | 新增 |
| B16 | 从endpoint模板创建token复制配置；之后修改endpoint不影响已发token；运行期只读token | 新增 |
| C13 | 准入前按实际字节有界接收原始请求体；接收阶段并发/内存预算生效；队列按任务数和请求体字节限制；JSON解析、operation/table校验在工作线程；格式错误可排队后返回 | 新增 |
| C14 | 单数据源默认同时执行5个（全局10未用满）；两个数据源各5可满10；单源部署同时调高单源并发和Hikari max后可用满10；等连接任务计入执行并发 | 新增 |
| C15 | REQUIRE_TRANSACTION默认；显式ALLOW_NON_TRANSACTIONAL后仅允许单DML；多行INSERT返回422 ATOMIC_BATCH_UNSUPPORTED；响应/日志transactional:false；中断提示可能部分生效/结果不确定且不自动重试 | 新增 |

MySQL真实集成验证事务/约束/锁，H2补开发测试；并发测试用阻塞夹具确定执行/排队数，不能只靠sleep猜测。任意驱动不可能全部测试，须区分“可尝试标准CRUD”与“已验证数据库清单”。压测记录硬件、库版本/引擎、索引、并发、返回大小、执行与排队p95，不编造性能承诺。

## 16. 删减/降级清单与原因

| V1.0章节/要求 | V1.1处置 | 原因/后续 |
|---|---|---|
| §5资源别名/列权限/rowPolicy，§6资源表，§12资源页面 | 移出首版，P1按需 | 超出薄网关；首版token表/操作白名单足够 |
| §8复杂AST、稳定分页、主键精确变更 | 改基本AND等值/in，SELECT限量，条件变更 | 减少平台化设计，尊重实际请求格式 |
| §5/§9方言认证前置 | 取消；标准SQL+元数据，高级能力单独说明 | 驱动接入不应受内置方言列表限制 |
| §10请求状态机/UNKNOWN核对 | 移到P1强幂等专题 | 首版不做分布式提交状态治理；错误仍需诚实 |
| §15复杂迁移编排 | 简化必要增量与兼容验证 | 当前规模不应强制复杂流程 |
| §16多AI任务包/§17验收 | 按薄范围重新排列并补并发矩阵 | 避免其他AI照旧要求扩建平台 |

## 17. 待用户确认事项（评审项，不阻塞文档交付）

1. 首批数据库/版本/表引擎；默认 `REQUIRE_TRANSACTION` 下哪些数据源需要管理员显式切换 `ALLOW_NON_TRANSACTIONAL`（切换后仅允许单条 DML，无回滚保证）。
2. UPDATE/DELETE允许条件批量影响多行、DELETE物理删除是否符合业务；首版不承诺影响行数上限保护。
3. 默认全局并发10、单源5、队列100/64MiB、接收并发20/64MiB、等待30秒、代理与客户端超时是否适配实际HTTP节点。
4. token表白名单是否需要跨schema/catalog；首版没有字段/行隔离是否可接受。
5. 是否立即需要分页、排序或版本自动递增；若需要应明确加到哪一期，不以未知参数静默降级。
6. 多实例是否首版就需部署；若是，全局并发配额/日志清理协调要单独补设计，本版本只提供每实例有界控制。

## 18. 技术依据

- [MyBatis Mapper XML：字符串替换](https://mybatis.org/mybatis-3/sqlmap-xml.html)：动态标识符不能当值绑定，`${}`需要外部验证。
- [Spring MVC 异步请求](https://docs.spring.io/spring-framework/reference/7.0/web/webmvc/mvc-ann-async.html)：DeferredResult释放初始Servlet线程，工作完成后异步dispatch；不消除连接/内存容量限制。

以上参考用于说明机制；实施时以仓库实际解析的版本文档为准。本蓝图没有执行构建、部署、数据库迁移或业务代码修改。
