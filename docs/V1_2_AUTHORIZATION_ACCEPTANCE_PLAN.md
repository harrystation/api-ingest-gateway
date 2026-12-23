# V1.2 用户数据源授权验收计划

状态：**Step 1/2/3/4 已完成并经过 review；Step 5 已实现并等待 review（本计划仍是全部 V1.2 的验收基线）**。Step 2/3/4 的 H2、真实 MySQL、运行时和 table-info 证据见各自验收记录；Step 5 的前端、角色路由、授权/Token 失效、隔离浏览器、手册和 409/元数据/换号/批次证据见 [V1_2_STEP5_ACCEPTANCE.md](V1_2_STEP5_ACCEPTANCE.md)。后续 Step 6 发布验收仍未完成，不能因本计划列出而视为已验收。

基线：`7538e7f`（v1.1.0），迁移 V1～V6，V1.1 验收记录 229 项后端测试通过；V1.2 新增 V7/V8 后必须保持 V1.1 行为。

## 1. 验收层次与数据

### 1.1 层次

1. **合同/单元**：DTO、权限集合运算、版本冲突、错误码、审计动作和锁顺序。可用现有 MockMvc/Service 测试和新增测试类。
2. **H2 集成**：真实 Spring 上下文、MVC、JPA/JDBC、事务、队列和 Token/授权/数据源状态；用 H2 MySQL 模式。
3. **真实 MySQL**：H2 不能替代迁移、外键、CHECK、唯一约束、行锁、回滚和 MySQL 分页/DDL 验证。
4. **真实浏览器**：ADMIN 授权页、数据源 CRUD/table-info 开关、Token 归属筛选、USER 我的数据源/我的 Token、受限创建/编辑、V1.1 软删除和一次性明文。
5. **数据面 table-info**：机器 Token、三层独立 `allowTableInfo`、结构化列/主键/参考 DDL/`ddlSource`/`ddlExact`、includeSample、最终有效权限、统一不存在/无权响应、有限调度和脱敏日志。
6. **旧接口/迁移**：V1→V8（或 V6→V7/V8）数据保留、旧 API Key、旧 `/api/insert` 数值合同、历史 Token 不自动获得 table-info。

### 1.2 标准数据

在隔离、可丢弃的 MySQL schema 和 H2 测试上下文中构造：

- ADMIN：`admin`（已改密）。
- USER A：`auth_a`，初始无授权。
- USER B：`auth_b`，初始无授权。
- 数据源：`sys_test`（另一独立目标库），允许操作默认全四项、`allowTableInfo=false`；另一个只允许 `INSERT`/`DELETE` 的数据源（如 `sys_delete_only`）；另建 `sys_tableinfo` 数据源，仅 `allowTableInfo=true`（或 CRUD/table-info 组合），用于 table-info-only 场景。
- 目标表：至少两张表（不同 schema 同名表、同 schema 不同名表），用于验证物理表身份不能按字符串或默认 schema 绕过；含主键/索引/不同列类型，用于参考 DDL/结构化列/样本测试。
- 独立 ADMIN 会话 A/B 用于并发授权；独立用户会话 A/B 用于越权。

每次验收必须清理测试 schema；不得连接生产库、不得修改服务器运行文件或读取部署凭据。

## 2. 逐项验收矩阵

| # | 场景 | 预期 | 主要层次 |
|---|---|---|---|
| 1 | ADMIN 给 `auth_a` 授权 `sys_test` 的指定表/操作 | 创建成功、当前指针唯一、审计成功同事务；A 的 `/api/me/data-sources` 只显示该数据源/表/操作 | H2、MySQL、浏览器 |
| 2 | USER 没有授权 | `/api/me/data-sources` 为空；创建 Token 403；管理 API `/api/admin/**` 403；不泄漏管理员数据源/JDBC | H2、MySQL、浏览器 |
| 3 | 数据源上限为 `INSERT`/`DELETE` | 授权不能保存 `SELECT`/`UPDATE`（400/403 按契约）；Token 也不能选择；尝试保存失败且无部分授权 | H2、MySQL |
| 4 | 用户 Token 不超出授权表/操作 | 用授权范围创建成功；请求授权外数据源/表/操作在创建/编辑/数据调用均拒绝（401/403 按契约）；数据库无未授权写入 | H2、MySQL |
| 5 | A 与其他用户 Token | A 不能读取、编辑、轮换、撤销、软删除 B 的 Token；统一 404，不泄漏存在性；B 的 Token 不受影响 | H2、MySQL、浏览器 |
| 6 | USER 伪造 `userId`、归属类型、授权 ID | 请求体中出现归属/授权字段被 400 拒绝；服务端从会话取归属；不能改变 Token 类型/归属/授权 | H2、MySQL |
| 7 | USER 元数据接口 | 只返回授权表/列；查询未授权表、跨 schema、大小写/默认 schema 变体被拒绝；没有 JDBC/连接用户名/密码/连接池 | H2、MySQL、浏览器 |
| 8 | 编辑授权 | 授权版本递增；该授权关联的现有用户 Token 全部撤销；改回原范围后旧 Token 不恢复；新 Token 才能使用新范围 | H2、MySQL |
| 9 | 撤销后重新授权 | 旧授权保留历史、撤销不可恢复；新授权新 id；旧 Token 仍无效；必须重新创建 Token | H2、MySQL |
| 10 | 用户停用/重新启用 | 停用使用户会话失效并撤销该用户归属 Token；重新启用不恢复旧 Token；角色变化不自动扩大 Token 权限 | H2、MySQL、浏览器 |
| 11 | 排队期间收回权限 | 排队任务在 worker 执行前被拒，目标库无写入；已开始/已提交事务不被承诺强行回滚 | H2、MySQL（真实锁/队列） |
| 12 | Token 创建/轮换与授权修改并发 | 授权行锁/版本串行化；授权修改后旧 Token 不可用；新建/轮换 Token 不能绕过新授权；不出现有效越权凭据 | H2、MySQL 并发 |
| 13 | 两个 ADMIN 并发授权 | 同一用户/同一数据源只能一条当前授权，另一个冲突；不同数据源可并行；历史/当前指针不重复 | H2、MySQL |
| 14 | 数据源 CRUD/table-info 上限收缩 | 旧 Token、旧 API Key、旧 `/api/insert` 不能执行被移除 CRUD 操作；关闭 tableInfo 后旧 Token 不能 table-info；上限/能力扩大不自动给 Token 增加其自身没有的权限 | H2、MySQL |
| 15 | V1.1 升级 | 旧数据源默认四种 CRUD、`allowTableInfo=false`；旧 ADMIN Token 保持 ADMIN、`allowTableInfo=false`；旧 API Key 保持旧语义/数值合同；V6 归档 Token 历史保留；V1.1 管理页面原有 Token 软删除可用 | H2、MySQL、浏览器 |
| 16 | H2 与真实 MySQL 迁移/约束 | V1→V7/V8 或 V6→V7/V8 的空库、旧数据、重复启动通过；外键/CHECK/唯一/索引生效；数据保留；重复迁移 0 | H2、MySQL |
| 17 | 授权业务失败审计 | 授权/Token 业务失败不留下成功审计或部分授权；独立失败审计存在；成功审计与业务同事务 | H2、MySQL |
| 18 | 成功审计与业务事务 | 成功审计插入失败使授权/Token/用户停用业务回滚；失败审计独立写入；摘要不含密码/JDBC/明文/hash | H2、MySQL |
| 19 | V1.1 Token 单个/批量软删除 | 只允许已撤销 Token；100 个/批；按 id 排序锁；任一项不合条件整批回滚；归档历史/日志保留；并发重复归档冲突 | H2、MySQL、浏览器 |
| 20 | 旧 `/api/admin/api-keys` 和 `/api/insert` | 保留旧请求头/格式/数值 code；数据源移除 INSERT 后拒绝；错误仍为旧数值合同 | H2、MySQL |
| 21 | ADMIN 管理用户 Token | 列表可按归属筛选；可编辑范围内配置/轮换/撤销/软删除；不能改归属/授权/数据源；不能创建归属他人的 Token；轮换保持 USER 归属 | H2、MySQL、浏览器 |
| 22 | 用户 Token 输入插件 | USER 创建固定 `json`；非 json 被拒绝；管理员 Token 仍保持 V1.1 插件选择 | H2、MySQL |
| 23 | 授权表真实元数据 | 不存在的表、歧义表、错误 schema/大小写、跨 schema 同名表不能保存为授权；授权表在后续执行中仍经真实元数据解析 | H2、MySQL |
| 24 | 数据源停用/重新启用与删除 | 停用不自动改写授权/Token，请求失败和队列取消生效；重新启用按当前授权重新可用（默认）；有授权历史时数据源不能物理删除并返回 `DATASOURCE_IN_USE` | H2、MySQL |
| 25 | 角色变更为 ADMIN | 已有用户授权/Token 不被自动删除或扩展；不再获得新的自助 Token 入口（默认）；ADMIN 可管理、撤销它们 | H2、MySQL、浏览器 |
| 26 | 缓存/分页/排序/错误码 | 授权/Token 分页 envelope、白名单排序、`status` 过滤、404 防泄漏、409 版本冲突、400 校验、403 权限、401 未认证与当前错误约定一致 | H2、MySQL、浏览器 |
| 27 | 无敏感信息泄漏 | USER 投影、数据面响应、错误、审计和日志不泄漏连接凭据或 Token 秘密；ADMIN 配置接口可按契约返回非秘密 URL/数据库用户名，密码、Token hash/密文不返回 | H2、MySQL、浏览器 |
| 28 | 数据源 CRUD/tableInfo 变更审计 | 仅写 `DATASOURCE_UPDATE` 并标出 CRUD/`allowTableInfo` 变化，不生成/伪装 `DATA_SOURCE_GRANT_REVOKE` | H2 |
| 29 | USER 首次登录未改密 | `/api/me/**` 返回 403 `PASSWORD_CHANGE_REQUIRED`；改密后才可访问；不能提前创建 Token | H2、Browser |
| 30 | ADMIN Token 的创建人停用/降级 | 该 ADMIN Token 不自动撤销；仍遵守数据源当前启用/操作上限；显式撤销才失效；创建人只记审计 | H2、MySQL |
| 31 | 给 ADMIN 新建授权 / ADMIN 调 `/api/me` | 新建授权对 ADMIN 目标拒绝；ADMIN 调用 `/api/me/**` 返回 403；ADMIN 使用 `/api/admin/**` | H2、MySQL |
| 32 | 已提升为 ADMIN 的 USER 旧授权/旧 Token | 旧 Token 仍按原授权有效且不自动扩大；旧授权可被 ADMIN 读取/撤销/编辑，但不新增自助 Token；新授权目标规则见 #31 | H2、MySQL、Browser |
| 33 | table-info 三层独立权限 | DS/授权/Token 三层均开启 table-info 时可调用；仅 SELECT/INSERT 不推导；任一层关闭即 403；管理员 Token 只受 DS/Token 两层 + 格式约束 | H2、MySQL |
| 34 | 只有 table-info 的授权/Token | 数据源、授权、Token 可只有 `allowTableInfo=true` 且 `allowedOperations=[]`；USER 可自助创建；`/api/v1/data` 的 CRUD 被拒；table-info 无样本成功 | H2、MySQL、浏览器 |
| 35 | includeSample 与 SELECT | `includeSample=true` 必须最终有效 SELECT；无 SELECT 整个请求 403，不能部分返回结构；最多 10 行；不写目标库；样本预算/类型转换沿用 SELECT 规则 | H2、MySQL |
| 36 | 不存在/无权表统一响应 | 不存在的表与不在有效表集合的表返回相同 403/安全消息；不能通过 catalog/schema/table 大小写、默认 schema或换 schema 探测 | H2、MySQL |
| 37 | 结构化列/主键/参考 DDL | 返回规范物理表身份、结构化列（含 primaryKey）、主键列表、参考 DDL、`ddlSource`（DATABASE/JDBC_METADATA/NONE）和 `ddlExact`（仅 DATABASE 为 true）；DDL 不执行 | H2、MySQL |
| 38 | 历史默认值 | 历史数据源/历史授权/历史 Token `allowTableInfo=false`；历史 Token 不自动获得；管理员显式在三层开启后新 Token 才能使用，旧 Token 不自动变化 | H2、MySQL、浏览器 |
| 39 | table-info 调度/预算/排队重查 | 与 `/api/v1/data` 共用接收准入、池/全局/单源许可、排队、执行预算、statement timeout、队列取消；排队后撤销授权/停用用户/关闭 tableInfo 在 worker 开始前拒绝且无目标读取/写入；不新增独立池 | H2、MySQL |
| 40 | 当前授权指针复合外键 | 尝试把 A 用户/数据源的当前指针指向 B 用户或另一数据源的授权，H2 与 MySQL 均因复合外键拒绝；主键 `(user_id,data_source_id)` 和 `grant_id` 唯一保留 | H2、MySQL |
| 41 | 锁/版本/元数据边界 | 目标元数据校验在元数据库行锁外；DS 上限/tableInfo、用户状态、授权版本、Token 状态在提交前重查；数据源上限/授权/用户改变按设计第 9 节返回 409/422/401/403；目标库元数据延迟不持有元数据行长锁；授权编辑/撤销先锁用户 | H2、MySQL、并发/故障注入 |
| 42 | table-info 登录边界 | ADMIN/USER 会话 JWT 不能调用 `/api/v1/table-info`；旧 API Key 不能；机器 Token 仅按三层权限；数据源停用/Token 撤销/排队后变化按现有数据面语义拒绝 | H2、MySQL |
| 43 | 参考 DDL 多方言/失败降级 | 支持方言返回 DATABASE/true；不支持方言返回由元数据生成的 JDBC_METADATA/false；无法生成 NONE/false；DDL 不可执行；元数据读取失败不伪造 DDL | H2、MySQL |
| 44 | table-info 日志/审计脱敏 | `data_call_log` 记录 `TABLE_INFO`、表/状态/样本行数/耗时/安全错误；不记录 DDL/列清单/样本值/Token/连接信息；不写管理审计；响应不泄漏未授权表/JDBC/密码 | H2、MySQL、日志查询 |
| 45 | table-info 能力变更生命周期 | 数据源关闭 tableInfo 即时受限；授权编辑/撤销使旧用户 Token 失效；Token 编辑/轮换检查 tableInfo 授权；历史 Token 不会因授权/数据源开启自动获得 tableInfo | H2、MySQL |
| 46 | table-info V7/V8 迁移 | `data_source`/`data_source_grant`/`api_token` 的 `allow_table_info` 回填 false；约束/索引；H2 与 MySQL 迁移、重复启动通过；旧数据行为不突变 | H2、MySQL |
| 47 | 数据源 only table-info/空 CRUD | DS CRUD 空但 `allowTableInfo=true` 允许；DS 两者都为空/关闭 400；授权/Token 同理；已有 DS/Token 不会默认空 CRUD | H2、MySQL |
| 48 | table-info 响应预算/无任意 SQL | 样本最多 10 行；不能传 columns/where/limit；响应大小预算、有界文本读取、statement timeout 生效；不执行 DDL/任意 SQL | H2、MySQL |
| 49 | table-info 队列后权限收缩/Token 轮换 | 排队期间关闭 tableInfo/撤销授权/停用用户/撤销 Token，worker 开始前拒绝；Token 轮换继承 tableInfo 并在授权收缩时失败；DDL/样本不泄漏 | H2、MySQL |
| 50 | 数据源能力字段省略/保留契约 | 创建省略 `allowTableInfo` 为 false、省略 CRUD 默认四项；更新省略字段保留原值；显式 `[]`/false 才清空/关闭；显式 null 不等于空/关闭；两者都无能力 400 | H2、MySQL |
| 51 | DDL 回退与整体响应预算 | 目标方言不支持/无结果才降级 `JDBC_METADATA`/`NONE`；超时、查询取消、连接中断/断开、权限/目标错误不得被回退掩盖；列+主键+DDL+样本+权限整体受响应大小预算，不截断成伪成功 DDL | H2、MySQL、故障注入 |
| 52 | 物理身份后表权限交集 | 授权表与 Token 表先经 `PhysicalTableResolver` 规范化到真实 `PhysicalTableKey`，再求交集；原始 JSON/字符串不相等但物理身份相同的表可正确相交，同名跨 schema/大小写不误相交 | H2、MySQL |
| 53 | 授权更新能力补丁语义 | 更新省略/null `allowedOperations` 保留现有 CRUD、省略/null `allowTableInfo` 保留原值；显式 `[]` 清空、显式 false 关闭；最终配置在事务内与锁定授权合并后校验至少一项和数据源上限；过期版本不能覆盖；全清空 400 不改版本/不写成功审计 | H2、MySQL |
| 54 | 失效授权 effective 返回 | 已撤销、非当前指针、目标用户停用或数据源停用时 `effectiveAllowedOperations=[]`/`effectiveAllowTableInfo=false`；保存值仍返回；用户/数据源重新启用后恢复按当前交集计算；不同时以响应字段替代鉴权 | H2、MySQL |
| 55 | 数据源删除与授权插入竞争 | 引用检查之后并发插入授权时外键保护数据；DELETE 映射为 409 `DATASOURCE_IN_USE`，不返回 500 或静默成功；授权/当前指针保留 | H2、MySQL |

## 3. 复用已有测试与需要的实现测试

### 3.1 直接复用

- 认证/角色/会话：[AuthApiTests.java](../backend/src/test/java/com/harrystation/ingest/auth/AuthApiTests.java)、[AuthRefreshRaceTests.java](../backend/src/test/java/com/harrystation/ingest/auth/AuthRefreshRaceTests.java)、[AuthLoginLockoutTests.java](../backend/src/test/java/com/harrystation/ingest/auth/AuthLoginLockoutTests.java)、[AuthCookiesTests.java](../backend/src/test/java/com/harrystation/ingest/auth/AuthCookiesTests.java)、[LastAdminConcurrencyTests.java](../backend/src/test/java/com/harrystation/ingest/auth/LastAdminConcurrencyTests.java)、[MySqlLastAdminIT.java](../backend/src/test/java/com/harrystation/ingest/auth/MySqlLastAdminIT.java)。
- Token/生命周期/轮换原子性：[ApiTokenApiTests.java](../backend/src/test/java/com/harrystation/ingest/token/ApiTokenApiTests.java)、[ApiTokenRotationAtomicityTests.java](../backend/src/test/java/com/harrystation/ingest/token/ApiTokenRotationAtomicityTests.java)、[Step8ContractTests.java](../backend/src/test/java/com/harrystation/ingest/Step8ContractTests.java)、[MySqlStep8IT.java](../backend/src/test/java/com/harrystation/ingest/MySqlStep8IT.java)。
- 数据执行/表解析/队列重查：[DataApiTests.java](../backend/src/test/java/com/harrystation/ingest/data/DataApiTests.java)、[DataCrudTests.java](../backend/src/test/java/com/harrystation/ingest/data/DataCrudTests.java)、[DataQueueTests.java](../backend/src/test/java/com/harrystation/ingest/data/DataQueueTests.java)、[DataSchedulingHttpTests.java](../backend/src/test/java/com/harrystation/ingest/data/DataSchedulingHttpTests.java)、[DataWriteTransactionTests.java](../backend/src/test/java/com/harrystation/ingest/data/DataWriteTransactionTests.java)。
- 数据源/连接池/故障：[DriverAndDataSourceApiTests.java](../backend/src/test/java/com/harrystation/ingest/DriverAndDataSourceApiTests.java)、[DataSourceLifecycleRaceTests.java](../backend/src/test/java/com/harrystation/ingest/datasource/DataSourceLifecycleRaceTests.java)、[Step8FaultInjectionTests.java](../backend/src/test/java/com/harrystation/ingest/Step8FaultInjectionTests.java)。
- 审计事务：[Step7AuditTransactionTests.java](../backend/src/test/java/com/harrystation/ingest/Step7AuditTransactionTests.java)、[Step7AuditRedactionTests.java](../backend/src/test/java/com/harrystation/ingest/Step7AuditRedactionTests.java)、[Step7ManagementTests.java](../backend/src/test/java/com/harrystation/ingest/Step7ManagementTests.java)。
- 旧接口：[LegacyInsertBaselineTests.java](../backend/src/test/java/com/harrystation/ingest/LegacyInsertBaselineTests.java)、[LegacyIngestExceptionHandlerTests.java](../backend/src/test/java/com/harrystation/ingest/LegacyIngestExceptionHandlerTests.java)、[LegacyUserMigrationTests.java](../backend/src/test/java/com/harrystation/ingest/LegacyUserMigrationTests.java)。
- 事务/锁/MySQL：[MySqlConcurrencyIT.java](../backend/src/test/java/com/harrystation/ingest/data/MySqlConcurrencyIT.java)、[MySqlCrudIT.java](../backend/src/test/java/com/harrystation/ingest/data/MySqlCrudIT.java)、[MySqlTableTransactionIT.java](../backend/src/test/java/com/harrystation/ingest/data/MySqlTableTransactionIT.java)、[MultiAccountMysqlIT.java](../backend/src/test/java/com/harrystation/ingest/auth/MultiAccountMysqlIT.java)。

### 3.2 必须新增的实现测试（Step 2～6）

- 授权 API：ADMIN 创建/列表历史/详情/编辑版本冲突/撤销/重新授权；目标用户角色/用户或数据源不存在/表未找到/操作或 table-info 超上限；当前授权唯一；历史保留；只有 table-info 的授权允许，至少一项能力。
- 用户 Token API：USER 自身隔离、A/B 越权 404、伪造 owner/grant 字段、创建/编辑/轮换授权收缩、无授权、数据源停用、输入插件固定、table-info-only Token、soft delete 批量回滚。
- 数据执行：用户 Token 在表/CRUD/数据源上限三层交集；table-info 独立三层能力；排队后授予撤销、用户停用、授权版本变化、Token 轮换并发；旧 API Key 的 INSERT 上限。
- table-info API：机器 Token、三层 allowTableInfo、只有 table-info、includeSample 与 SELECT、最多 10 行、统一 403、最终有效权限、结构化列/主键/DDL/`ddlSource`/`ddlExact`、共享调度/预算/排队重查、data_call_log 记录 TABLE_INFO/脱敏、无管理审计、旧 API Key/管理 JWT 拒绝。
- 并发：两个 ADMIN 同时创建授权、同时编辑授权、授权编辑与 Token 创建/轮换、用户停用与 Token 创建/轮换、授权编辑与管理员 Token 操作；DS 上限/tableInfo 改变、授权/用户/Token 状态改变在锁外校验后提交前重查；目标元数据在校验阶段不持元数据库行锁；`data_source_grant_current` 复合外键拒绝跨用户/跨数据源指针。
- 迁移：H2/MySQL 的 V1→V8 或 V6→V7/V8；数据源默认 CRUD + `allowTableInfo=false`、管理员 Token 回填 ADMIN + `allowTableInfo=false`、旧 API Key、V6 归档、CHECK/复合外键/唯一、重复启动。
- 审计：授权/Token/用户停用成功同事务；授权或 Token 创建失败无成功审计；成功审计写入失败回滚业务；USER 自助审计 actor 为 USER；摘要脱敏；table-info 不写管理审计但写脱敏 data_call_log。
- 页面：ADMIN 授权页、数据源 CRUD/table-info 开关、Token 归属/能力筛选、USER 我的数据源/我的 Token、受限创建/编辑/轮换、批量软删除、无授权提示、无连接信息；本版不要求 table-info 浏览器页面。

### 3.3 Step 3 实现测试与契约澄清

Step 3 已新增：

- H2 主合同：[UserTokenApiTests.java](../backend/src/test/java/com/harrystation/ingest/token/UserTokenApiTests.java)（8 项）、[UserTokenMigrationTests.java](../backend/src/test/java/com/harrystation/ingest/token/UserTokenMigrationTests.java)（V7→V8、历史回填、CHECK/复合 FK）。
- H2 受控并发：[UserTokenConcurrencyTests.java](../backend/src/test/java/com/harrystation/ingest/token/UserTokenConcurrencyTests.java)（9 项）：Token 创建 vs 授权编辑/撤销/数据源能力收缩；Token 轮换 vs 授权编辑；Token 轮换 vs 用户停用；授权批量撤销 vs 轮换；ADMIN+USER 同时编辑同一 Token；软删除 vs 撤销；软删除与轮换不同 Token；H2 最终数据库状态断言。
- 真实 MySQL：[MySqlUserTokenIT.java](../backend/src/test/java/com/harrystation/ingest/token/MySqlUserTokenIT.java)（用户 Token 生命周期/授权失效/用户停用/数据源暂停/归属与复合 FK 约束）和 [MySqlMigrationVerifier.java](../backend/src/test/java/com/harrystation/ingest/tools/MySqlMigrationVerifier.java)（空库 V1→V8、V1→V8 升级、V7→V8 历史回填、重复启动）；入口 [verify-v12-step3-mysql.ps1](../scripts/verify-v12-step3-mysql.ps1)。
- Step 3 明确/补齐的契约（同步在 API 文档）：
  - `GET /api/me/data-sources` 使用 `{"items":[...]}`，只返回用户启用、授权未撤销、当前指针且数据源启用的有效授权；数据源停用不显示，也不撤销已有用户 Token。
  - `GET /api/me/data-sources/{id}/columns` 必须同时有当前授权的 `allowTableInfo=true` 和数据源当前 `allowTableInfo=true`；只有 CRUD（包括只有 INSERT）不能看结构。
  - USER Token 请求不包含 `inputPluginCode`，服务端固定 `json`；出现该字段按未知字段 400。
  - USER Token 编辑为补丁语义：名称/表/操作/`allowTableInfo`/`enabled` 省略或 null 保留；`expiresAt` 省略或 null 清除；显式 `[]` 清空 CRUD，最终必须至少一项能力。
  - ADMIN 编辑 USER Token 使用同一补丁语义，但 `dataSourceId`/`inputPluginCode` 只能省略、null 或传当前值；其他值 403。ADMIN Token 编辑保持 V1.1 语义。
  - V8 历史 `api_token` 全部 ADMIN、owner/grant 为空、`allow_table_info=false`；不创建用户 Token。
- Step 3 未实现的 Step 4 内容保持：`/api/v1/table-info` 执行、`/api/v1/data` 的运行时授权交集、排队后重查、完整前端；因此 Step 3 不能独立部署。

### 3.4 Step 4 实现测试与契约澄清

Step 4 已新增/执行：

- H2 权限与入口：[Step4RuntimeAuthorizationTests.java](../backend/src/test/java/com/harrystation/ingest/Step4RuntimeAuthorizationTests.java)（ADMIN/USER 数据源上限与授权交集、owner/grant/version、真实物理表交集、角色提升不扩权、未知归属/坏配置 fail-closed、源停用）；[Step4LegacyCapabilityTests.java](../backend/src/test/java/com/harrystation/ingest/Step4LegacyCapabilityTests.java)（API Key 配置 INSERT 上限、旧 `/api/insert` 数值错误、不写目标库、旧 Key 不能调用 table-info）。
- H2 table-info：[TableInfoApiTests.java](../backend/src/test/java/com/harrystation/ingest/TableInfoApiTests.java)（结构/主键/参考 DDL/有效权限、无样本不执行 SELECT、空/10/11 行、仅 table-info Token、SELECT-only Token、缺失/越权统一 403、大小写规范化、USER 运行时失效、严格 JSON/UTF-8/Content-Type/认证、BLOB 样本类型、整体响应预算、数据源停用、TABLE_INFO 日志/无管理审计/不更新 last_used_at）；[ReferenceDdlProviderTests.java](../backend/src/test/java/com/harrystation/ingest/data/ReferenceDdlProviderTests.java)（原生超时不回退、显式不支持才回退）。
- H2 排队交错：[Step4QueueRecheckTests.java](../backend/src/test/java/com/harrystation/ingest/Step4QueueRecheckTests.java)（排队后授权撤销/编辑、用户停用、数据源操作收缩、Token 配置修改、table-info 的授权/DS/Token tableInfo 收缩；拒绝后断言未获取目标连接、未执行样本 SQL/未写入）。
- 真实 MySQL：[MySqlStep4IT.java](../backend/src/test/java/com/harrystation/ingest/MySqlStep4IT.java)（原生 `SHOW CREATE TABLE`、USER 运行时交集、DS 操作收缩、样本 10 行/截断、授权撤销、排队后撤销、旧接口 INSERT 上限、跨 schema 拒绝、停用用户拒绝）；入口 [verify-v12-step4-mysql.ps1](../scripts/verify-v12-step4-mysql.ps1)，同时回归 `MySqlUserTokenIT` 和 V8 迁移基线。
- 结果：H2 **294 项**（57 个 H2 测试类，0 失败/错误）；Step 4 新增 H2 25 项（Runtime 5、TableInfo 8、Legacy 2、Queue 8、DDL unit 2）。真实 MySQL 8.3.0：`MySqlStep4IT` 4、`MySqlUserTokenIT` 3、`MySqlGrantIT` 3、`MySqlLastAdminIT` 2 项通过，V8 空库/V1→V8/V7→V8 迁移基线通过。

Step 4 明确/补齐的契约：

- 运行时鉴权与 `ApiTokenResponseMapper` 的展示有效字段分离；运行时每次重新读取 token/owner/grant/version/DS，无权限缓存。未知归属、缺失/损坏配置拒绝；展示端对损坏的 grant 配置 fail-closed 返回空有效范围而非信任其 display 数据。
- `includeSample` 若出现必须为 JSON boolean，显式 null/字符串/其他类型 400；省略 false。
- 原生 DDL 仅对 MySQL 兼容方言（mysql/starrocks）使用已解析表对象的 `SHOW CREATE TABLE`；驱动明确不支持（`SQLFeatureNotSupportedException`）或方言不支持才回退有界元数据 DDL；H2 等使用 `JDBC_METADATA`；视图无原生 DDL 时 `NONE`。超时/取消/连接/权限/目标错误不回退。
- 整体 table-info 响应（列/主键/DDL/权限/样本/外壳）受统一响应预算；DDL 读取/构造有界。
- `TABLE_INFO` 只进入 `data_call_log`，不写管理审计；日志筛选的 operation 枚举在 OpenAPI 与现有 LogsView 筛选源码中加入 TABLE_INFO；CRUD `DataOperation` 保持四类。
- 旧 API Key 配置在数据源关闭 INSERT 时不能新建/继续启用；旧 `/api/insert` worker 重查 INSERT 上限并保持数值错误/Retry-After。
- 未新增迁移；V1～V8 未修改。

### 3.5 Step 5 页面、角色与浏览器验收

Step 5 已新增/执行：

- API 契约补充：授权响应 `userTokensRevoked`（列表/详情/创建 0，编辑/撤销为服务端同事务撤销数量），后端 H2 断言；OpenAPI schema 和 API 文档同步。
- 前端实现：`api.js` 增加 ADMIN 用户授权和 `/api/me/**` 方法；`router.js` 角色 meta/重定向；`AppLayout` 角色菜单（ADMIN“用户与授权”折叠菜单、USER 只“我的数据源/我的 Token”）；ADMIN 数据源 CRUD/tableInfo 表单、用户授权历史/当前/effective/失效原因/version 409/关联失效确认、Token 归属筛选/只读 USER Token；USER 我的数据源安全投影/表列、我的 Token 创建/编辑/轮换/撤销/单删/批删/分页、table-info-only、一次性明文、换号/会话清理；LogsView 的 TABLE_INFO 筛选已随构建包含。
- 前端测试：原会话 7 项 + 新角色/表身份/能力交集/异步 scope 6 项，共 **13 项通过**；`pnpm build` 通过，静态资源重建并打入 JAR。
- 后端回归：`userTokensRevoked` 字段导致的后端改动已跑全量 H2 **296 项 / 57 个 H2 测试类（0 失败/错误）**，并重跑真实 MySQL Step 4 脚本（`MySqlStep4IT` 4、`MySqlUserTokenIT` 3、V8 迁移基线）和 Step 2 `MySqlGrantIT` 3，均通过。
- 隔离浏览器：`verify-v12-step5-browser.ps1` 构建临时源码/JAR（不复制 data、运行数据库或凭据），启动独立端口和临时元/目标 H2，真实 Edge 无头执行 `frontend/tests/v12-step5.e2e.mjs`，结果 `V12_STEP5_BROWSER_OK`。证据截图在 `docs/step5-screenshots/`（测试账号/本地 H2，无生产凭据或明文 Token）。覆盖：
  - ADMIN 首次改密、用户/数据源/Token/日志/归属筛选/只读 USER Token，以及打开用户与授权菜单。
  - 数据源仅 INSERT/DELETE 时授权表单只出现 INSERT/DELETE；SELECT/UPDATE 不可勾选。
  - A/B 两个 USER 首次改密；USER 菜单/直接 ADMIN URL 拒绝；A/B 各自数据源投影；A 的明文/Token 不进入 B 页面或本地存储；同上下文换号后不残留旧 Token。
  - A 创建 table-info-only 与 CRUD-only Token；table-info 默认 false、无 SELECT 样本 403、table-info-only 插入 403、CRUD-only 真实 INSERT 200、SELECT/越权表 403；验证数据源计数确认目标表增量和越权表 0。
  - 轮换、撤销、单删、批量 21 项跨页、末页删除后回退第 1 页。
  - 授权编辑撤销关联 Token 并显示服务端 `userTokensRevoked`；重新授权生成新授权但旧 Token 仍 401；用户停用使会话/Token 失效，恢复后旧 Token 不复活；数据源暂停/恢复按当前权限生效；失权后仍可列出/清理已撤销 Token。
  - 409 保留未提交表单并显示服务端最新内容；坏数据源元数据错误与空列表分开展示；TABLE_INFO 日志筛选；窄屏和长表名/长路径可读。
- 未覆盖/限制：鉴权后的慢响应和双击重复提交没有在浏览器中人为注入延迟，由 6 项异步 scope/表单禁用测试和 7 项会话竞态测试覆盖机制；旧 V1.1 Step7 浏览器脚本的 USER no-access 断言已不适用于 Step 5，未重跑完整旧脚本；未做真实 MySQL 浏览器、生产部署、多实例或 Step 6。

## 4. 迁移与升级验证

1. H2：新建 V1→V8、旧数据 V1→V8、V6→V7→V8、重复启动。检查字段默认值、约束、外键、当前授权指针复合外键、历史授权。
2. 真实 MySQL：同一套迁移，使用隔离 schema 和专用账号；不能只验证 H2；验证当前指针跨用户/跨数据源复合外键拒绝。
3. 升级数据：
   - 旧 `data_source` 获得四项 CRUD、`allowTableInfo=false`；
   - 旧 `api_token` 全为 ADMIN、owner/grant 为空、`allowTableInfo=false`（历史 Token 不自动获得 table-info）；
   - 旧 `api_key` 仍保留，旧 `/api/insert` 行为不变、无 table-info；
   - V6 归档 Token 仍隐藏但历史保留；`allowTableInfo` 历史值保留；
   - 旧用户角色/停用状态不被改写；旧数据源授权（若存在历史行）`allowTableInfo=false`；
   - 旧数据源/旧 Token 的 CRUD 行为不因空操作规则或 table-info 新增突变。
4. 迁移后执行一次 V1.1 回归，确认旧管理页面、旧 API Key、旧 `/api/insert` 数值错误不倒退。
5. 迁移失败/重复/中断时，不留下半迁移的约束或没有回填的数据源；以 Flyway 事务/脚本边界和迁移测试为准。

## 5. 并发验证方法

- H2 和真实 MySQL 各做至少：
  - 两个 ADMIN 各自在一个事务/请求中给同一 USER/同一数据源创建授权，断言仅一个当前授权、另一个冲突。
  - 授权编辑与用户 Token 创建/轮换并发，断言没有在新版本/撤销后仍可用的 Token。
  - 用户停用与 Token 创建/轮换并发，断言停用后没有可用用户 Token。
  - Token 数据面/table-info 排队后撤销授权/停用用户/关闭 tableInfo，断言 worker 执行前拒绝且无目标读取/写入。
  - 数据源 CRUD/tableInfo 上限收缩与已有 Token 调用，断言被移除操作/能力返回拒绝。
  - 向延迟的 JDBC 元数据提供者发起授权/编辑，断言元数据库行锁期间不等待目标元数据；提交前若 DS 版本/授权版本/用户状态改变则按设计第 9 节拒绝，不留下成功审计。
  - 尝试把当前授权指针指向另一用户/另一数据源的授权，断言 H2/MySQL 复合外键拒绝；并发创建同一用户/DS 只有一个当前授权。
- 使用真实线程/请求屏障，不使用凭经验的重试掩盖竞争；如果测试需要重复，记录重复次数和失败样本。
- 不引入 JVM 表锁/全局锁/状态机；不得通过“所有写串行化”实现结果。

## 6. 浏览器验收

- ADMIN：
  1. 新建/编辑/撤销用户授权；编辑前看到 Token 失效提示；版本冲突提示。
  2. 数据源配置能看到并保存 CRUD 允许操作和“允许查看表结构”；两者都为空时不能保存；超出上限的授权选项不可选。
  3. 授权页可只开启 table-info、CRUD 操作全不选；保存后页面对应显示当前有效范围/历史。
  4. Token 页可按归属用户/类型、table-info 能力筛选；用户 Token 归属/数据源只读；管理端创建 Token 仍为 ADMIN；历史 Token 不默认开启 table-info。
  5. V1.1 有效/已撤销/全部筛选、单个/批量软删除、一次性明文保持。
- USER：
  1. 登录后看到“我的数据源/我的 Token”，看不到管理菜单。
  2. 无授权时明确提示联系管理员；有授权时只显示安全投影（含 table-info 能力）。
  3. 创建 Token 时只显示授权数据源/表/CRUD 操作和 table-info；可以只选 table-info；无法提交超出范围。
  4. 查看/编辑/轮换/撤销/软删除自己的 Token；看不到他人 Token；不能改归属/数据源。
  5. 数据源上限/tableInfo 或授权修改后刷新页面显示当前有效范围/失效提示。
- 真实 Edge 运行并使用脱敏截图；不把管理员密码、JDBC 配置或 Token 明文写入截图/报告。

## 7. 回归与验收出口

V1.2 全部完成（Step 6）前，必须满足：

- V1.1 既有后端测试全部通过，且 V1.2 新测试通过；真实 MySQL 专项测试通过。
- H2/MySQL 迁移通过；V1.1 升级数据保留，旧 ADMIN Token/API Key 行为符合兼容策略。
- ADMIN/USER 真实浏览器流程通过；V1.1 软删除/一次性明文不回归。
- 授权/Token 的用户隔离、表/操作/数据源上限、撤销/重新授权、用户停用、排队重查、并发、审计/脱敏均有证据。
- table-info 的三层独立 `allowTableInfo`、只有 table-info、includeSample SELECT/10 行、最终有效权限、DDL/`ddlSource`/`ddlExact`、统一不存在/无权、共享调度/预算/排队重查/脱敏日志均有证据；历史 Token 未自动获得该能力。
- 当前授权指针复合外键、锁外元数据校验、提交前版本/状态重查在 H2 和真实 MySQL 上均有证据；没有把目标库网络等待放进元数据行长锁。
- 明确记录未验证项（真实多实例、真实用户物理删除、真实生产备份工具等不因 V1.2 自动变成已验证）。

## 8. 执行边界

- 本步骤不写测试代码、不运行新功能测试、不改数据库/服务器。
- 每一步实现完成后只做该步骤的合同/集成/真实 MySQL/浏览器所需的测试，并单独提交等待 review。
- 第 6 步汇总最终测试数量、迁移、并发、浏览器、审计和未验证项；全量结果必须在验收记录中给出 commit、命令、退出码和实际计数。
