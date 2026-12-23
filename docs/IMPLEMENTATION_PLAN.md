# V1.1 实施步骤（8 步）

> V1.1 的 8 步已按既有节奏完成并发布为 `v1.1.0`（当前 HEAD `7538e7f`）；以下内容保留 V1.1 历史记录，仅按发布结果标注 V1.1 完成状态。V1.2 用户数据源授权闭环的六步计划与 Step 1 状态见文末。

状态：按用户指定的 8 步节奏执行；**每一步提交一次，完成一步后停下等待 review，不提前做后续步骤**。  
实施基线：[docs/ARCHITECTURE_BLUEPRINT.md](ARCHITECTURE_BLUEPRINT.md)  
接口契约：[docs/API_CONTRACT.md](API_CONTRACT.md)  
Step 2 管理接口：[docs/DRIVER_DATASOURCE_API.md](DRIVER_DATASOURCE_API.md)

## 进度

| 步骤 | 内容 | 状态 |
|---|---|---|
| 1 | 基线与契约 | 已完成（已 review） |
| 2 | 驱动与数据源 | 已完成（已 review） |
| 3 | 登录与 token | 已完成（已 review） |
| 4 | JSON + INSERT 最小链路 | 已完成（已 review） |
| 5 | 完整 CRUD | 已完成（已 review） |
| 6 | 完整并发控制 | 已完成（已 review，含 review 修复） |
| 7 | 后台与运行管理 | 已完成（V1.1 发布） |
| 8 | 集成与故障验收 | 已完成（V1.1 发布） |

## 执行约定

1. 每一步产生一个独立 commit；commit 后停止，等待用户 review 再进入下一步。
2. 第 4 步从一开始就使用独立、有界的数据执行池和 `DeferredResult`，先提供简单容量拒绝；第 6 步再完善公平排队、单源限制、取消和生命周期，避免同步控制器返工。
3. 调用日志从第 4 步开始记录；第 7 步补日志查询页面和清理任务。
4. 管理端前端可从第 3 步开始逐页配套开发，不必全部集中到最后。
5. 每次交付汇报固定包含：
   - 本步目标、对应 commit、代码目录；
   - 改了什么，以及拿不准的地方；
   - 执行的测试命令和实际结果。
6. 优先检查正确性、安全边界、并发与资源释放、兼容性；按严重程度处理问题。

## 8 步验收重点

| 步骤 | 实现内容 | 本步验收重点 |
|---|---|---|
| 1 | 基线与契约 | 项目可构建；固定 CRUD DTO、错误响应、token 配置、事务策略、并发配置定义；接口无歧义；旧 `/api/insert` 基线测试通过 |
| 2 | 驱动与数据源 | 驱动上传/加载、数据源 CRUD、连接池、连接测试、真实表列元数据；路径安全、凭据脱敏、连接释放、引用删除检查 |
| 3 | 登录与 token | 登录/注册开关/首次改密；token 绑定数据源、插件、允许表和操作；撤销有效、权限不能绕过、插件选择明确 |
| 4 | JSON + INSERT 最小链路 | 输入插件 SPI/注册表、工作线程解析、元数据验证、参数化 INSERT、事务策略、旧接口适配；单行成功、多行回滚、非事务策略、注入防护 |
| 5 | 完整 CRUD | SELECT、UPDATE、DELETE；简单 where；类型转换、结果限额、数据库错误映射；无条件变更拒绝、条件绑定正确、错误可读且脱敏 |
| 6 | 完整并发控制 | 全局/单源调度、有界队列、排队超时、取消、动态调整、优雅停机；10/5 限制、队列满 429、不提前占连接、无任务泄漏 |
| 7 | 后台与运行管理 | 管理页面、配置中心、调用日志、审计与清理；前后端真实联调、配置生效语义、敏感信息保护 |
| 8 | 集成与故障验收 | 锁等待、死锁、提交断链、池耗尽、兼容迁移、压测与恢复；不盲目重试写入、不虚报回滚、管理 API 仍可用 |

## V1.1 四项补充要求（实现时必须遵守）

1. 输入插件由 **token** 绑定：token 保存 `input_plugin_code`（默认 `json`）；endpoint 仅作可选配置模板，创建 token 时复制，运行时以 token 为准；客户端不能通过请求参数切换；插件支持的操作必须覆盖 token 允许操作；Content-Type 不匹配返回 415。
2. JSON 业务解析放在**工作线程**：准入前只做请求头/token/Content-Type 检查并读取有界原始请求体；接收阶段有独立并发/内存预算；队列限制任务数和请求体总字节；格式错误可能排队后才返回。
3. 并发是**两层限制**：全局默认 10、每数据源默认 5；单源默认用不满全局，单源部署可同时调高单源并发和 Hikari max；工作线程等待连接也计入执行并发。
4. 写入事务策略：`REQUIRE_TRANSACTION` 默认；`ALLOW_NON_TRANSACTIONAL` 需管理员显式启用，且每请求仅允许一条 DML（单行 INSERT 或一次条件 UPDATE/DELETE）；拒绝多行 INSERT（422 `ATOMIC_BATCH_UNSUPPORTED`）；响应和日志标记 `transactional:false`；中断可能部分生效或结果不确定，不自动重试。

## 已确认事项（review 回复）

- 保留前置提交 `213094f`，不改写 Git 历史。
- 旧管理前端中断是开发阶段已知问题，第 3 步恢复；当前版本不能作为完整可用版本发布，不临时搭 Session 桥接。
- 错误 JSON 省略空值字段、INSERT 同批字段集合相同，均已接受。
- OpenAPI 不阻塞步骤 1/2，但最迟在前端正式接新接口前补齐。
- 认证基础已有不等于认证验收通过；其问题登记在第 3 步。

## 前置提交 213094f 未完成项（第 3 步处理）

1. **[P2] refresh 轮换缺少事务边界**：当前先消费旧 token，再独立插入新 token；新 token 插入失败会丢失会话，并发重放可能发生 family 已撤销后新 token 又插入的竞态。第 3 步必须用事务包裹正确边界，并补：
   - 插入新 token 失败时的事务回滚/恢复测试；
   - 同一 refresh token 并发消费测试、已消费 token 重放测试；
   - 撤销 family 的持久化必须独立于可能抛出异常的事务，不能随异常一起回滚。
2. 登录失败锁定尚未实现（`auth.login.max-failures` / `auth.login.lock-minutes` 已定义）。
3. 机器 token 管理、token 绑定 `input_plugin_code` / 允许表 / 允许操作、endpoint 配置模板尚未实现；属于第 3 步。
4. 认证/注册/改密/refresh/CSRF 的自动化测试不足，编译和手工验证不等于验收；第 3 步补齐。
5. OpenAPI 全文尚未生成；最迟在第 3 步前端正式接入新接口前补齐。

> **Step 3 状态（review 通过）**：登录、注册开关、首次改密、JWT/refresh 会话、登录失败锁定、机器 Token 管理和可复用 Token 认证/作用域服务、OpenAPI、管理前端恢复已完成。refresh 事务/并发/重放/改密与停用竞态、最后管理员并发保护、前端会话代次、旧 refresh 响应隔离和 Cookie 写入串行化已补齐测试；真实前端联调记录和测试命令见 [docs/STEP3_ACCEPTANCE.md](STEP3_ACCEPTANCE.md)。endpoint 模板在本步按“可选”未实现，留在后续配置/管理页面步骤。
>
> **Step 4 状态（review 通过）**：JSON 输入插件、工作线程解析、独立有界执行池和 `DeferredResult`、真实物理表解析/授权、严格 INSERT 校验与参数化写入、事务策略、`data_call_log` 和旧 `/api/insert` 适配已完成；测试与边界记录见 [docs/STEP4_ACCEPTANCE.md](STEP4_ACCEPTANCE.md)，review 修复见 [docs/STEP4_REVIEW_FIXES.md](STEP4_REVIEW_FIXES.md)。排队超时/取消、单源并发限制、接收/排队内存预算、元数据缓存和优雅停机留在第 6 步。
>
> **Step 5 状态（review 通过，含 P1 修复）**：在共享 `/api/v1/data`、JSON 插件、Token 认证、物理表授权、有界执行池和异步取消保护上实现 SELECT/UPDATE/DELETE 基础 CRUD；SELECT 显式列、简单 AND where、默认 100/最大 1000 的 limit、`limit+1` 截断、类型转换和响应大小限制；UPDATE/DELETE 非空 where、主键/生成列保护、参数化条件与更新值、0 行成功、事务/非事务策略；四类操作写入 `data_call_log`。H2 全量测试与隔离真实 MySQL 验证记录见 [docs/STEP5_ACCEPTANCE.md](STEP5_ACCEPTANCE.md)，SELECT 文本有界读取/响应有界计数的 P1 修复见 [docs/STEP5_REVIEW_FIXES.md](STEP5_REVIEW_FIXES.md)。分页、排序、聚合、JOIN、复杂 DSL、字段级权限和资源权限不提前实现；第 6 步继续负责公平调度、独立排队超时、内存预算、执行中取消、动态调整与优雅停机。
>
> **Step 6 状态（review 通过，含两处 review 修复）**：`/api/v1/data` 与 `/api/insert` 共用接收并发/内存预算、原始请求体所有权转移、排队容量/内存/超时、全局和单源公平执行许可、执行预算/Statement 取消、数据源停用队列取消、运行时配置快照、指标/日志、MySQL 锁等待/取消/死锁验证和显式停机顺序。具体实现、验证和边界见 [docs/STEP6_ACCEPTANCE.md](STEP6_ACCEPTANCE.md)，实现 commit 为 `f1a9977`。review 修复停机排空毫秒/纳秒换算和计时回调延迟时启动前再次检查排队期限，已先收录于 `a891517`，见 [docs/STEP6_REVIEW_FIXES.md](STEP6_REVIEW_FIXES.md)。保留 Step 5 的有界文本读取、响应预算、事务失败连接淘汰和旧接口兼容；不增加元数据缓存、复杂权限、自动重试或 V2 功能。
>
> **Step 7 状态（详细返工完成，待 review）**：新增 ADMIN 设置中心（`{version,items}`、全局 generation + 行版本、持久化/默认/生效/pendingRestart、硬上限/交叉校验、敏感键排除）、机器 Token/旧接口调用日志 SQL 分页、管理审计（目标操作同事务、失败审计独立、脱敏）、四任务保留清理（批/时间预算、固定 cutoff、PARTIAL/FAILED、单实例互斥）、清理记录 365 天保留、运行状态快照（主路径 `/api/admin/runtime`、兼容别名 `/api/admin/data-runtime`）以及用户/设置/运行状态/调用日志/审计/清理页面。V3 增加 `cleanup.schedule`，V4 增加 `admin_settings_state`，V5 增加日志/审计/清理索引。旧数组接口保留兼容，新页面使用 SQL 分页。真实 Edge 浏览器流程、截图、真实 MySQL V5 迁移与 Step 7 专用 IT 已执行；具体实现、验证和边界见 [docs/STEP7_ACCEPTANCE.md](STEP7_ACCEPTANCE.md)。Step 6 review 修复保留在 `a891517`；Step 7 首版为 `acef505`、`112ae6b`，本次详细返工与验收文档同提交。保留既有数据面并发/取消/停机行为，不进入第 8 步，不实现 endpoint 模板、元数据缓存、应用/成员授权或分布式清理锁。
>
> **第 4/5 步执行边界已落地**：`PhysicalTableResolver` 先按驱动元数据规则把 token 允许表和请求表解析到同一个真实物理对象，核对授权后使用该对象生成 SQL；排队期间不持有目标 JDBC 连接，工作线程在获准执行和排队后重查 token 状态、允许表/操作及数据源/插件绑定。

> **Step 8 状态（集成、故障、性能与发布验收完成，待 review）**：先收录 Step 7 review 修复（驱动目录启动快照、配置缓存代次保护）到 `c2123c3`，随后执行 H2 全量、前端、OpenAPI、真实 MySQL 迁移/步骤 4-8、真实 Edge 浏览器、故障与并发、真实打包应用优雅停机、元数据/插件备份恢复、多实例边界和 30 分钟性能稳定性验收。新增 `MySqlStep8IT`（9 项真实 MySQL HTTP 端到端）、`Step8ContractTests`、`Step8FaultInjectionTests`、性能/停机/多实例/备份恢复脚本，以及 `STEP8_ACCEPTANCE.md`、`PERFORMANCE_REPORT.md`、`DEPLOYMENT.md`、`BACKUP_RESTORE.md`、`RELEASE_CHECKLIST.md`。没有新增业务范围或迁移；V1 推荐单实例，多实例的配置传播/清理/登录计数限制见 Step 8 验收。OpenAPI 已补齐唯一 `operationId` 并以零警告通过。不扩展到 V2 范围，未推送、部署或操作生产库。

## 后续非阻塞改进

- `LegacyIngestExceptionHandler.safeFrameworkMessage` 目前仍使用框架 `ProblemDetail` 的 detail 文本；后续应按异常类型映射固定安全消息，避免框架异常携带用户输入。
- `DataRequestJsonParser` 留在后端内置实现侧，不提前拆入 SPI API；SPI 保持小而稳定。
- 服务端口统一为 `3316`；部署配置、README、allowed-origins 和调用示例需要保持一致，不再继续使用旧端口。
- OpenAPI 最迟在前端正式接新接口前提供。

## 历史说明

在 8 步节奏确定之前，仓库已有一个前置提交 `213094f`（V2 元数据库基础和认证基础，含 JWT/refresh/拦截器）。用户已确认保留该提交、不改写历史；后续继续按上面步骤推进。用户 review 时另说明服务端口记为 `3316`。

## 元数据库环境与第 2 步补充验收（用户确认）

- 开发和常规快速测试使用 H2 元数据库；生产使用独立 MySQL 元数据库（可复用已有 MySQL 实例中的独立库与账号），不能把目标业务库与元数据库混为一谈。
- 第 2 步已增加真实 MySQL 的 Flyway 迁移验证，H2 的 MODE=MySQL 不替代该验证；验证记录见 [docs/MYSQL_MIGRATION_VERIFICATION.md](MYSQL_MIGRATION_VERIFICATION.md)。
- 使用隔离、可丢弃的测试 schema，不连接生产库、不清理用户现有库。配置凭据从环境变量注入，不提交密码。
- 已实际验证（2026-12-22，MySQL 8.3.0）：空 MySQL schema 应用全部迁移并启动；V1 旧结构及代表性旧用户/数据源/API Key 数据升级到当前结构；外键、配置默认值及旧数据转换正确；重复执行不重复迁移、不重置旧 BCrypt 密码哈希；实际打包应用重复启动不重复迁移，修改管理员密码后旧密码登录失败、新密码成功。临时 schema 已删除。可重复执行脚本见 `scripts/verify-mysql-migration.ps1`。
- 生产 MySQL 配置示例仍需在部署步骤中按环境变量方式补充；本次验证未改动生产配置。

---

## V1.2 用户数据源授权闭环（v1.2.0）

状态：**Step 1/2/3/4 已完成并经过 review；Step 5 已实现并等待 review。** Step 5 完成 ADMIN 用户授权/数据源能力/用户 Token 归属、USER 我的数据源/我的 Token、角色路由、关联失效确认、中英手册和隔离浏览器验收；尚未进入 Step 6、未部署、未推送。
基线：`aba4e8f`（Step 3 review 修复）之上继续；运行版本仍为 `v1.1.0`，迁移 V1～V8；当前部署状态不变，不修改服务器上的运行文件。
计划迁移：V7 与 V8 均已实现；Step 4 未新增迁移，V1～V8 未修改。

### 六步执行计划

| 步骤 | 内容 | 状态 |
|---|---|---|
| 1 | 冻结角色、权限矩阵、授权生命周期、数据增量、接口契约、兼容规则和验收计划；含独立 table-info/DDL/样本权限 | 已通过 review |
| 2 | 数据源 CRUD/table-info 上限、用户授权后端（V7） | 已实现，待 review |
| 3 | USER 自助 Token（`/api/me/data-sources`、`/api/me/tokens`、TableInfo-only Token）与 V8 | 已实现，待 review |
| 4 | 数据执行时权限检查（创建/运行两层）+ `POST /api/v1/table-info` 共用调度/预算/排队重查 | 已实现，待 review |
| 5 | ADMIN/USER 页面、菜单、归属/table-info 展示、授权/数据源表单 | 已实现，待 review |
| 6 | 迁移、并发、完整验收和发布记录 | 未开始 |

### 执行约定（V1.2）

- 每一步单独提交；完成后停下等待 review，不自动进入下一步。
- 第 1 步只写设计和契约，不改业务代码、不新增/修改迁移、不改服务器配置、不改现有数据库、不部署。
- 权限关系冻结为：`数据源允许操作 ∩ 用户当前有效授权 ∩ Token 自身权限`；表范围同时授权且必须与 Token/请求统一解析为真实 `catalog/schema/table`。table-info 是数据源/授权/Token 三层独立的 `allowTableInfo` 能力，不从 CRUD 操作推导；`allowedOperations` 可为空但必须至少拥有一项能力（CRUD 或 table-info）。
- 新增唯一数据面入口 `POST /api/v1/table-info`（机器 Token）：结构化列/主键、参考 DDL、`ddlSource`/`ddlExact`、最终有效权限；`includeSample=true` 额外要求 SELECT，最多 10 行，无 SELECT 整个请求拒绝；不存在/无权表统一响应；复用有界调度/预算/排队重查/脱敏日志。
- 历史数据源/授权/Token `allowTableInfo=false`；历史 Token 不自动获得 table-info。
- 授权修改/撤销使用数据库行锁和版本；授权编辑/撤销会使关联用户 Token 失效，重新授权不恢复旧 Token；不引入 JVM 表锁、全局串行锁或请求状态机。目标 JDBC 元数据校验在元数据库行锁外，提交前重查数据源/用户/授权/Token 版本与状态；锁顺序和结果见设计第 9 节。
- 当前授权指针使用 `(grant_id,user_id,data_source_id)` 复合外键，主键和 `grant_id` 唯一保留。
- 旧 `/api/insert`、旧 API Key、V1.1 Token 软删除和管理员 Token 保持兼容；数据源 CRUD 上限同样约束旧接口；旧 API Key 不获得 table-info。
- 不实现应用/组织/租户、自定义角色平台、字段/行级权限、审批流、权限 DSL、集群限流、CRUD 执行链重构；不提供 table-info 浏览器页面/任意 SQL/DDL 执行。
- 本版 baseline 的 V1.1 验收记录为 229 项后端测试；V1.2 需保持 V1.1 回归通过并补充新测试。
- Step 1 review 通过后的三个契约细节已补入：创建时 `allowTableInfo` 省略默认 false、更新省略保留原值；table-info 的 DDL 回退不得掩盖超时/取消/连接中断，整个响应受大小预算；表权限在物理身份规范化后求交，不直接比较原始 JSON/字符串。
- Step 2 的实施边界：数据源能力字段和授权版本/撤销状态本步落库；授权编辑对关联 Token 的失效、Token 绑定授权版本和全部数据面拦截在后续步骤接入，不能把该后续行为标为本步验收。
- Step 2 验证结果：H2 249 项通过（V1.1 229 + 新增 20；0 失败/错误）；真实 MySQL 8.3.0 的 V6→V7 迁移和 `MySqlGrantIT` 3 项通过；OpenAPI 45 paths / 61 唯一 operationId；临时目录打包成功。详见 [V1_2_STEP2_ACCEPTANCE.md](V1_2_STEP2_ACCEPTANCE.md)。
- Step 2 review 修复：授权更新省略/null 能力字段保留原值、显式空/false 才收缩；事务内按锁定授权合并并重查版本；effective 在授权撤销/非当前/用户停用/数据源停用时为空；数据源删除后并发插入映射为 409 `DATASOURCE_IN_USE`。测试见 Step 2 验收记录。
- Step 3 实施边界：数据源停用不撤销 Token；授权编辑/撤销、用户停用会撤销关联 USER Token（ADMIN Token 不受影响）；`allowTableInfo` 独立于 CRUD，`/api/me/data-sources/{id}/columns` 需要当前有效授权和数据源的 table-info；USER Token 输入插件固定 `json`；USER Token 名称/表/操作/`allowTableInfo`/`enabled` 补丁语义与 `expiresAt` 清除语义见 API 第 4.7 节。Step 3 仍未实现数据面运行时交集、table-info 执行/排队重查和前端，不能独立部署。
- Step 3 验证结果：H2 全量 267 项通过（V1.1 229 + Step 2 20 + Step 3 18；52 个 H2 测试类，0 失败/错误）；真实 MySQL 8.3.0 的 V8 空库/V1→V8/V7→V8 迁移通过，`MySqlUserTokenIT` 3 项、Step 2 `MySqlGrantIT` 3 项、`MySqlLastAdminIT` 2 项通过；OpenAPI 55 paths / 72 唯一 operationId；隔离临时源目录打包成功（31,465,349 bytes，SHA-256 `6E6A953C8FDAA5C1BB8AD902C63CE1B1D0BB41EA1982E1D3FCE874F2BB3BC549`）。详见 [V1_2_STEP3_ACCEPTANCE.md](V1_2_STEP3_ACCEPTANCE.md)。
- Step 4 实施边界：Step 4 不新增迁移，V1～V8 未改；运行时鉴权与展示用 `ApiTokenResponseMapper` 分离，ADMIN/USER 的 token/owner/grant/version/data-source/plugin 交集在 worker 开始前重查；`/api/v1/data` 与旧 `/api/insert` 保留调度/事务/响应/数值合同；`/api/v1/table-info` 只接受机器 Bearer，独立严格 JSON，`includeSample` 需要当前有效 SELECT，DDL/样本/列/权限整体受预算限制，`data_call_log` 只记安全字段。完整前端/Step 5 与发布验收不在本步。
- Step 4 验证结果：H2 全量 294 项通过（V1.1 229 + Step 2 20 + Step 3 18 + Step 4 25；57 个 H2 测试类，0 失败/错误）；真实 MySQL 8.3.0 的 V8 迁移基线、`MySqlStep4IT` 4 项、`MySqlUserTokenIT` 3 项、`MySqlGrantIT` 3 项、`MySqlLastAdminIT` 2 项通过；OpenAPI 56 paths / 73 唯一 operationId；隔离临时源目录打包成功（31,502,164 bytes，SHA-256 `C4DC0407A1F77B1DC944420A695053094BCBFB849E065D102E4DC71EA3FA5288`）。随后用户 Step 4 修复提交 `faecb0f` 补齐复合主键顺序和 includeSample 默认值；详见 [V1_2_STEP4_ACCEPTANCE.md](V1_2_STEP4_ACCEPTANCE.md)。
- Step 5 实施边界：Step 5 不改 V1～V8、不提升版本、不新增迁移；新增授权响应 `userTokensRevoked` 为服务端同事务撤销数量；前端只调用既有 `/api/admin/**` 与 `/api/me/**`，不绕过契约；角色路由拒绝直接输入他人页面；USER 明文只存在于创建/轮换时的本地内存态弹窗，不进入存储/URL/日志；浏览器验收使用隔离端口、H2 临时元库/目标库和新构建静态资源，不停止现有预览。
- Step 5 验证结果：后端 H2 全量 **296 项 / 57 个 H2 测试类**通过（0 失败/错误，含 `userTokensRevoked` 断言）；前端 **13 项**通过（原会话 7 + 角色/能力/异步 6），`pnpm build` 通过；隔离实例浏览器 **V12_STEP5_BROWSER_OK**（19 张脱敏截图，ADMIN+A/B、IN/OUT 范围、table-info、授权失效、DS 暂停、批次删除/分页、409、元数据错误、换号与会话失效）；真实 MySQL 8.3.0：Step 4 脚本（含 `MySqlStep4IT` 4、`MySqlUserTokenIT` 3、V8 迁移基线）和 Step 2 `MySqlGrantIT` 3 通过；OpenAPI `1.2.0-step5` 56 paths / 73 唯一 operationId；隔离打包成功（31,516,747 bytes，SHA-256 `398E331E510B90FB3F2E33789B2F0257E09EE93160074710B317209BD6A85CE3`）。详见 [V1_2_STEP5_ACCEPTANCE.md](V1_2_STEP5_ACCEPTANCE.md)。

### Step 1 文档

- [V1_2_AUTHORIZATION_DESIGN.md](V1_2_AUTHORIZATION_DESIGN.md)：现状与缺口、角色/页面权限、三层权限（含独立 `allowTableInfo`）、授权生命周期、Token 归属、数据库增量（含当前指针复合外键）、锁外元数据校验与锁/版本矩阵、table-info 执行链、审计、页面、兼容与非目标。
- [V1_2_AUTHORIZATION_API.md](V1_2_AUTHORIZATION_API.md)：ADMIN 授权接口、USER 自助接口、管理端 Token 调整、独立 table-info 接口/DDL/样本/最终权限、错误码、分页/版本、审计和兼容。
- [V1_2_AUTHORIZATION_ACCEPTANCE_PLAN.md](V1_2_AUTHORIZATION_ACCEPTANCE_PLAN.md)：55 项完整验收矩阵、H2/MySQL/浏览器层次、迁移、并发和回归出口；含 table-info、历史默认值、复合外键、锁/版本和重查场景。
- [V1_2_STEP2_ACCEPTANCE.md](V1_2_STEP2_ACCEPTANCE.md)：Step 2 实际测试结果、V7/MySQL 迁移、锁/版本、安全边界、打包结果和未验证项。
- [V1_2_STEP3_ACCEPTANCE.md](V1_2_STEP3_ACCEPTANCE.md)：Step 3 实际测试结果、V8/MySQL 迁移、归属隔离、关联失效、锁顺序、OpenAPI/打包和未实现边界。
- [V1_2_STEP4_ACCEPTANCE.md](V1_2_STEP4_ACCEPTANCE.md)：Step 4 实际实现、运行时授权/排队重查、table-info、H2/MySQL、OpenAPI/打包和未完成项。
- [V1_2_STEP5_ACCEPTANCE.md](V1_2_STEP5_ACCEPTANCE.md)：Step 5 页面/路由/手册、H2/前端/MySQL/隔离浏览器、409/元数据/换号/批次验收、OpenAPI/打包和未覆盖项。

Step 1 的设计/契约已通过 review；8 个原确认项按用户答复冻结，见设计文档第 13 节，不再等待逐项确认。Step 2/3/4 已通过 review；Step 5 已完成并等待 review，当前不进入 Step 6、不推送、不部署。

### Step 5 review 修复后的交接

ADMIN/USER Token 轮换响应加会话与页面生命周期检查及防重入；创建响应补页面离开检查；元数据弹窗切换/关闭同时失效表与列请求。前端 26 项通过；真实 MySQL Step4 5 项/UserToken 3 项及迁移脚本通过；最终隔离 JAR 的完整 Edge 流程与新增延迟场景通过。未改迁移/版本/运行服务，未推送部署。

Step 5 已修复并验证，下一步为 Step 6 最终验收。详见 V1_2_STEP6_EXECUTION_PLAN.md；历史“Step 5 等待 review”描述由本段取代。Step 6 未执行，不提前发布。
### V1.2.0 最终交付
Step 6 已完成：302后端/26前端、冻结包MySQL与浏览器、30分钟稳定性、恢复和停机通过；服务器已按用户本轮授权升级，账号/密码/数据源保留，schema V8。历史待review/禁止发布停止点由本轮明确发布授权取代。详见 V1_2_STEP6_ACCEPTANCE.md、V1_2_DEPLOYMENT.md。
