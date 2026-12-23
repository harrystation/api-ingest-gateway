# V1.2 用户数据源授权设计

状态：**Step 1/2/3/4 已完成并经过 review；Step 5 已实现并等待 review（本文件仍是全部 V1.2 的设计基线）**。Step 2 实现数据源能力上限/`allowTableInfo`、ADMIN 用户授权后端、V7；Step 3 实现 V8、用户 Token 归属、`/api/me/**` 投影与自助 Token、关联失效和管理端兼容；Step 4 实现统一运行时授权、排队后重查、`/api/v1/table-info`、受控 DDL/样本/预算/日志、旧接口 INSERT 上限和真实 MySQL 专项；Step 5 实现 ADMIN 用户与授权折叠菜单、数据源能力、USER 我的数据源/我的 Token、角色路由、table-info-only、归属筛选、关联失效确认和中英手册；未部署、未推送。

基线与版本：

- 仓库：`https://github.com/harrystation/api-ingest-gateway`
- 基线提交：`7538e7f`，标签 `v1.1.0`，迁移 `V1`～`V6`
- 计划版本：`v1.2.0`
- V1.1 验收记录：[V1_1_ACCEPTANCE.md](V1_1_ACCEPTANCE.md)（记录显示后端全量 229 项、真实 MySQL Token API 11 项通过；本步骤未重跑测试）
- 本步骤不修改 `V1`～`V6`，不重做 V1.0/V1.1 的修复、Token 软删除、页面标题或部署配置

关联文档：[V1.2 API 契约](V1_2_AUTHORIZATION_API.md)、[V1.2 验收计划](V1_2_AUTHORIZATION_ACCEPTANCE_PLAN.md)。

## 1. 目标与非目标

目标链路：

> ADMIN 创建用户 → 配置数据源操作上限 → 授权用户使用指定数据源、表和操作 → USER 创建自己的 Token → 应用使用该 Token 执行 CRUD。

实际权限：

```text
数据源操作上限
∩ 用户当前有效授权（数据源、表、操作）
∩ Token 自身权限
```

表权限：

```text
用户当前授权表
∩ Token 自身允许表
```

本版还包括独立的“查看表结构”能力（`POST /api/v1/table-info`，机器 Token）；它不是 INSERT/SELECT 的隐含能力，而是数据源/授权/Token 三层的独立 `allowTableInfo` 权限。资源正常返回时同时返回本次凭据的最终有效权限。

本版不实现：应用、组织、租户、自定义角色平台、角色继承、字段级/行级权限、审批流、复杂权限 DSL、集群全局限流、CRUD 执行链重构、元数据缓存、endpoint 模板、用户物理删除、Token 输入插件自助选择、数据源/用户/Token 的物理删除、table-info 的任意 SQL/任意列选择/超过 10 行样本、旧 API Key 的 table-info 能力。

## 2. 现状与缺口（基于 `7538e7f` 实际代码）

### 2.1 实际实现

| 模块 | 当前实际行为 | 关键位置 |
|---|---|---|
| 角色与登录 | 只有 `ADMIN`/`USER`；`AuthUser` 从 JWT 的 `sub` 重读数据库用户和角色；`token_version` 用于改密、停用、角色变更后让 access token 失效 | [AdminAuthInterceptor.java](../backend/src/main/java/com/harrystation/ingest/auth/AdminAuthInterceptor.java)、[UserService.java](../backend/src/main/java/com/harrystation/ingest/auth/UserService.java)、[UserRepository.java](../backend/src/main/java/com/harrystation/ingest/auth/UserRepository.java) |
| 路由保护 | `AdminAuthInterceptor` 只匹配 `/api/admin/**`、`/api/auth/me`、`/api/auth/change-password`；`/api/admin/**` 对 USER 返回 403；没有 `/api/me` 路由 | [WebConfig.java](../backend/src/main/java/com/harrystation/ingest/config/WebConfig.java)、[AuthController.java](../backend/src/main/java/com/harrystation/ingest/auth/AuthController.java) |
| 用户停用/角色 | 停用、角色变更使 access token 和 refresh 失效；**不处理任何机器 Token**；没有用户物理删除接口 | [UserService.java](../backend/src/main/java/com/harrystation/ingest/auth/UserService.java)、[UserRepository.java](../backend/src/main/java/com/harrystation/ingest/auth/UserRepository.java) |
| 数据源 | CRUD、按 `version` 乐观锁、停用/启用、连接测试、表列元数据、删除前检查 token/endpoint/API Key 引用；没有允许操作字段；没有用户授权关系 | [DataSourceController.java](../backend/src/main/java/com/harrystation/ingest/datasource/DataSourceController.java)、[DataSourceService.java](../backend/src/main/java/com/harrystation/ingest/datasource/DataSourceService.java)、[DataSourceRecord.java](../backend/src/main/java/com/harrystation/ingest/datasource/DataSourceRecord.java) |
| 数据源响应 | 管理端返回脱敏后的 JDBC URL、原始 `username`、`hasPassword`；不返回密码密文；没有 USER 投影 | [DataSourceResponse.java](../backend/src/main/java/com/harrystation/ingest/datasource/DataSourceResponse.java)、[JdbcUrlPolicy.java](../backend/src/main/java/com/harrystation/ingest/datasource/JdbcUrlPolicy.java) |
| Token | 全部在 `/api/admin/tokens`；没有 owner、owner type、grant、grant version；创建/更新/轮换只校验 DS 存在/启用、插件、允许表和操作，未校验表真实存在或 DS 操作上限；所有写操作使用 `SELECT ... FOR UPDATE`，没有 token `version`；`lastUsedAt` 从未更新 | [ApiTokenController.java](../backend/src/main/java/com/harrystation/ingest/token/ApiTokenController.java)、[ApiTokenService.java](../backend/src/main/java/com/harrystation/ingest/token/ApiTokenService.java)、[ApiTokenRepository.java](../backend/src/main/java/com/harrystation/ingest/token/ApiTokenRepository.java) |
| Token 软删除 | V6 的 `api_token_archive` 只是隐藏标记；`api_token` 行、hash、配置、调用日志保留；归档前必须已撤销；归档 Token 仍计数据源引用；`findByTokenHash` 不排除归档行，但因为已撤销而不会通过认证 | [V6__token_archive.sql](../backend/src/main/resources/db/migration/V6__token_archive.sql)、[ApiTokenRepository.java](../backend/src/main/java/com/harrystation/ingest/token/ApiTokenRepository.java) |
| 数据面 | `/api/v1/data` 入口按 hash 认证并排队；worker 通过 `authenticateById` 重读 Token，检查 DS/插件是否变化、操作、DS 启用，再用真实元数据解析表；排队后权限变化会被重查；执行开始后没有再次检查 | [DataController.java](../backend/src/main/java/com/harrystation/ingest/data/DataController.java)、[DataProcessingService.java](../backend/src/main/java/com/harrystation/ingest/data/DataProcessingService.java)、[ApiTokenScopeService.java](../backend/src/main/java/com/harrystation/ingest/token/ApiTokenScopeService.java)、[PhysicalTableResolver.java](../backend/src/main/java/com/harrystation/ingest/data/PhysicalTableResolver.java) |
| 表解析 | 允许表与请求表都经 JDBC 元数据解析到真实 `catalog/schema/table`；省略 catalog/schema 不是通配符；授权使用解析后的真实标识 | [PhysicalTableResolver.java](../backend/src/main/java/com/harrystation/ingest/data/PhysicalTableResolver.java) |
| 表结构与参考 DDL | Step 4 已实现机器 Token 的 `/api/v1/table-info`、`includeSample`、三层 `allowTableInfo`、参考 DDL、`ddlSource`/`ddlExact`、结构化列/主键和最终有效权限；原管理端表/列接口保留 | [MetadataService.java](../backend/src/main/java/com/harrystation/ingest/metadata/MetadataService.java)、[DataSourceController.java](../backend/src/main/java/com/harrystation/ingest/datasource/DataSourceController.java) |
| 旧接口 | `/api/insert` 只用旧 `api_key`（`X-API-Key`），仅 INSERT；没有操作上限、归属、过期、撤销；V2 同时保留 `api_key` 并把旧行复制成 `api_token`，两套凭据都可独立使用 | [ApiKeyService.java](../backend/src/main/java/com/harrystation/ingest/apikey/ApiKeyService.java)、[IngestService.java](../backend/src/main/java/com/harrystation/ingest/ingest/IngestService.java)、[V2__v11_foundation.sql](../backend/src/main/resources/db/migration/V2__v11_foundation.sql) |
| 审计 | `admin_audit_log` 记录 ADMIN 的 `/api/admin/**` 写操作；成功审计在业务事务内，失败/未建模操作由 `AdminAuditInterceptor` 兜底；USER 自助操作没有审计上下文 | [AdminAuditInterceptor.java](../backend/src/main/java/com/harrystation/ingest/audit/AdminAuditInterceptor.java)、[AdminAuditService.java](../backend/src/main/java/com/harrystation/ingest/audit/AdminAuditService.java) |
| 前端 | 路由守卫把任何 `role !== ADMIN` 送到 `/no-access`；菜单无条件显示全部管理项；Token/数据源/用户页面没有归属、授权或操作上限字段 | [router.js](../frontend/src/router.js)、[AdminLayout.vue](../frontend/src/layout/AdminLayout.vue)、[TokensView.vue](../frontend/src/views/TokensView.vue)、[DataSourcesView.vue](../frontend/src/views/DataSourcesView.vue) |
| 迁移 | `sys_user`、`data_source`、`api_key`、`api_token`、`data_call_log`、`admin_audit_log` 等现有结构；V6 只增加归档标记表 | [V1__init.sql](../backend/src/main/resources/db/migration/V1__init.sql)、[V2__v11_foundation.sql](../backend/src/main/resources/db/migration/V2__v11_foundation.sql)、[V6__token_archive.sql](../backend/src/main/resources/db/migration/V6__token_archive.sql) |

### 2.2 与本设计的缺口

1. `api_token` 只是 ADMIN 全局资源，没有归属用户、归属类型、关联授权或授权版本；USER 无法自助创建、查看、编辑、轮换、撤销或软删除 Token。
2. 没有用户数据源授权模型；`data_source` 没有允许操作上限；管理员创建 Token 时无法把表/操作限制在某个用户范围内。
3. 当前 Token 的表/操作只在执行 worker 解析，创建/更新只做语法和插件校验；用户自助场景必须在创建和运行两层都校验用户授权。
4. 当前用户停用只处理会话，不处理机器 Token；角色变更同样不处理机器 Token。V1.2 必须明确用户 Token 生命周期，同时不把“创建人”当“归属用户”。
5. 当前数据面 worker 只重查 Token、数据源和插件，不带用户身份，也没有授权版本；排队后的授权收缩、用户停用、授权修改必须在这里重新检查。
6. 当前 `DataSourceResponse` 暴露管理连接信息；当前没有用户侧只读数据源/表/列投影。新 USER 接口必须使用独立投影，不能复用 admin 列表。
7. 当前旧 `api_key` 无操作上限、无归属；数据源上限收缩后必须同时约束旧 `/api/insert` 和旧 API Key。
8. 当前审计拦截器只覆盖 `/api/admin/**`；如果 USER 自助 Token 操作需要“创建人”审计，必须增加 USER 命名空间的审计上下文，不能让它静默丢失。
9. 当前没有用户物理删除；只有停用。V1.2 不新增物理删除用户，也不能把停用冒充物理删除。
10. `last_used_at` 未更新、数据调用日志不含 owner/catalog/schema；这些是现有已知限制，V1.2 不扩大为数据调用链重构。
11. 当前没有独立的 `table-info` 能力：历史数据源、授权、Token 都没有 `allowTableInfo`；没有 DDL 生成路径；`/api/v1/table-info` 不存在。V1.2 必须把该权限作为三层独立能力加入，而不能从 SELECT/INSERT 推导。

## 3. 角色与页面权限

继续只使用 `ADMIN`、`USER`，不增加自定义角色、角色继承或通用 RBAC 平台。

| 能力 | ADMIN | USER |
|---|---|---|
| 登录、退出、改自己的密码 | 可以 | 可以 |
| 访问 `/api/admin/**` | 可以（除 mustChange 场景） | 不可以，403 |
| 管理用户、角色、停用、重置密码 | 可以 | 不可以 |
| 管理驱动、数据源、恢复连接测试、数据源操作上限 | 可以 | 不可以 |
| 查看、新增、编辑、撤销数据源授权 | 可以 | 不可以 |
| 查看全部 Token 及归属用户 | 可以 | 不可以 |
| 管理全部 Token（含用户归属 Token） | 可以 | 不可以 |
| 查看自己的授权范围 | 不作为主要入口；使用管理页面 | 可以 |
| 创建/编辑/轮换/撤销/软删除自己的用户 Token | 不作为主要入口；管理页面管理全部 | 可以 |
| 查看其他用户 Token | 可以 | 不可以 |
| 查看数据库密码、JDBC URL、连接用户名 | 可以（管理端仍脱敏显示） | 不可以 |
| 查看全局日志、审计、设置、运行状态 | 可以 | 不可以 |

权限矩阵的实现原则：

- 前端隐藏菜单只是交互控制；所有边界必须由后端执行。
- `ADMIN` 通过现有 `/api/admin/**` 管理全部 Token。用户 Token 的归属、归属类型和关联授权不能被管理端改成任意值；ADMIN 可以编辑自身权限范围内的配置、轮换、撤销、软删除用户 Token。
- `USER` 通过新 `/api/me/**` 自助管理自己的 Token；`/api/me/**` 需要 USER 会话且已完成首次改密，ADMIN 走管理端（已确认，见第 13 节）。
- 新建授权目标必须是 `USER` 账户；已有授权的账户后来提升为 ADMIN 时保留授权/Token，不再新增自助 Token，ADMIN 可读取/编辑/撤销。
- 页面结构：ADMIN 增加“用户与授权”折叠菜单（“用户管理”保留，“数据源授权”新增），数据源配置增加 CRUD 上限和“允许查看表结构”；USER 只有“我的数据源”“我的 Token”以及现有改密/退出（不含 table-info 权限勾选以外的数据访问）。
- 用户被提升为 ADMIN、降级或其他角色变化，不改变已存在 Token 的归属类型、归属用户或 Token 权限；角色本身不扩大数据范围。

## 4. 三层权限

### 4.1 数据源操作上限

- `data_source` 新增允许操作集合，取值 `INSERT/SELECT/UPDATE/DELETE`；另新增独立的 `allowTableInfo`（查看表结构）布尔权限。**table-info 不属于 CRUD 操作集合，不从任何 CRUD 操作推导。**
- 现有数据源在迁移时填充全部四种 CRUD；`allowTableInfo` 历史/默认值为 **false**（不自动开放新能力），管理员后续显式开启。
- 新建数据源未提供 `allowedOperations` 时默认全部四种，未提供 `allowTableInfo` 时默认 false；`allowedOperations` 显式为空的，只有在 `allowTableInfo=true` 时才合法，否则 400。**每个数据源必须至少拥有一种能力：至少一个 CRUD 操作或 `allowTableInfo=true`。** 整体停用仍使用现有 `enabled`。
- 更新数据源未提供 `allowedOperations` 时保留现有 CRUD 集合；未提供 `allowTableInfo` 时保留现有值；显式空数组/false 才表示清空/关闭。不得用 null 或空集合推断“全部权限”。
- 该上限是数据源对所有调用方式的共同上限：管理员 Token、用户 Token、旧 `/api/insert` 和旧 API Key 都必须遵守 CRUD 上限；`allowTableInfo` 约束机器 Token 的 table-info 能力。
- 上限收缩/关闭 tableInfo 后不静默改写用户授权表/操作或 Token 配置；运行时取交集，页面显示当前有效范围。数据源停用时 `allowTableInfo` 也不可用。
- 上限扩大/开启 tableInfo 不会自动给授权或 Token 增加它自身没有的能力。

### 4.2 用户数据源授权

每份历史授权包含：

- 用户、数据源。
- 允许的真实物理表集合（规范化后的 `catalog/schema/table`，不是字符串前缀、通配符或默认 schema 猜测）。
- 允许的操作集合；是数据源 CRUD 上限的子集，可以为空（当 `allowTableInfo=true` 时）。
- 独立的 `allowTableInfo`；必须来自数据源当前允许；与 CRUD 操作互不隐含。
- **至少一种能力**：`allowedOperations` 非空或 `allowTableInfo=true`。只有 table-info、没有 CRUD 的授权允许创建。
- 版本号；更新/撤销时增加，用于管理端乐观并发检查。
- 撤销时间；历史记录永久保留，当前指针按生命周期在撤销时删除、重新授权时替换。

当前有效授权由一张独立的当前指针表唯一确定：同一用户、同一数据源最多一个当前授权；历史授权可以有多条。当前授权行被撤销后删除指针，历史行保留 `revoked_at`。重新授权创建新的历史行和新的指针行，不能复用旧授权 id。

### 4.3 Token 自身权限

- Token 仍保存 `allowed_tables_json`、`allowed_operations_json`，并新增独立的 `allow_table_info`；用户 Token 创建时只能选择其当前授权中的数据源、表、CRUD 操作和 table-info 能力，且必须是授权集合的子集。
- 表授权使用与现有执行链相同的 `PhysicalTableResolver` 规则：授权表、Token 表、请求表统一解析到真实 `catalog/schema/table`。省略 catalog/schema 由连接默认值解析，不能当通配符。**表权限交集必须在物理身份规范化之后计算；不得直接比较原始 JSON 字符串、客户端输入字符串或未解析的大小写。**
- 管理员 Token（`owner_type=ADMIN`）保持现有 V1.1 的全局表/操作语义，但必须遵守数据源当前 CRUD 上限和 `allowTableInfo`；历史管理员 Token 的 `allowTableInfo` 默认为 false。
- 用户 Token（`owner_type=USER`）的权限来源固定为关联授权；不能由客户端请求扩大为授权之外的 DS、表、CRUD 操作或 table-info 能力。
- 每个 Token 必须至少拥有一项能力：CRUD 操作集合非空或 `allowTableInfo=true`。允许创建只有 table-info、`allowedOperations=[]` 的用户 Token。
- 授权和 Token 的 CRUD 权限仍是一个整体“表集合 × 操作集合”，不做每张表不同 CRUD 操作的矩阵；table-info 是整个有效表集合的结构查看能力，不按每张表单独开关（表集合本身仍限制哪些表）。

### 4.4 输入插件

当前唯一输入插件是 `json`，支持四种 CRUD。V1.2 的用户自助 Token 固定使用 `json`，不新增 USER 可选择的插件范围；管理员 Token 保持现有插件选择。这样可以避免在未定义“用户可见输入插件”接口前引入新的授权维度。若后续插件增加，必须重新评审插件与用户授权的关系。table-info 是通用元数据接口，不使用输入插件的 CRUD 解析；Token 仍必须绑定一个有效插件，插件的 CRUD 能力只影响 `/api/v1/data` 的 CRUD 操作，不影响 table-info。

### 4.5 旧 API Key

- 保留 `X-API-Key`、`/api/insert` 请求格式和数值错误合同。
- 旧 API Key 仍然只有 INSERT 语义，不新增归属用户或用户授权表。
- 旧 API Key 必须遵守数据源当前操作上限；数据源移除 INSERT 后，旧 `/api/insert` 和旧 API Key 都不得继续写入。
- V2 已复制的 `api_token` 行和历史 `api_key` 行都继续存在；它们分别遵守相应数据源操作上限。本版不改写 V2 迁移。
- 旧 API Key 不获得 table-info 能力；table-info 只接受机器 Token。

### 4.6 表结构查看能力（table-info）

**Step 4 已实现本能力。**

- 新增独立接口 `POST /api/v1/table-info`，使用机器 Token（`Authorization: Bearer igt_...`），不使用 ADMIN/USER 会话、不接受旧 API Key。
- 三层独立开关：`data_source.allow_table_info`、`data_source_grant.allow_table_info`、`api_token.allow_table_info`。最终有效能力聚合为：

```text
effectiveTableInfo
= 数据源 allowTableInfo
∩ 用户授权 allowTableInfo（管理员 Token 不经过用户授权）
∩ Token allowTableInfo
```

- table-info 不是 INSERT/SELECT 的副产品；有 SELECT 但没有 table-info 仍不能查看结构；有 table-info 但没有 CRUD 仍可查看结构（不能 includeSample）。
- 历史数据源/历史授权/历史 Token 的 `allowTableInfo` 默认均为 **false**，历史 Token 不自动获得；需要管理员显式在数据源、授权（如为 USER Token）和 Token 上开启。
- `includeSample=true` 额外要求本次凭据的最终有效 `SELECT`；没有 SELECT 时整个请求拒绝，不能只跳过或只返回结构。
- 返回结构化列信息、主键、参考 DDL、`ddlSource`、`ddlExact`、样本（如请求）、以及本次凭据的最终有效权限（CRUD 操作 + tableInfo + 有效表集合）。
- 不存在或无权访问的表使用统一响应，避免探测未授权表；不能通过 catalog/schema/table 大小写或默认 schema 绕过。
- 复用现有有界接收/排队/执行池、全局和单源许可、执行预算、statement timeout、排队后重查和 `data_call_log` 脱敏日志；不新增独立池或第二套调度。
- 具体请求/响应字段、DDL 来源和错误/日志规则见 API 契约第 5 节。

## 5. 授权生命周期与语义

### 5.1 创建

- 目标用户必须存在；目标用户可以是停用状态（允许预授权），但用户 Token 创建/轮换在用户停用时必须失败。目标数据源必须存在且处于可连接状态（表元数据验证需要）。表必须在真实 JDBC 元数据中解析成功；CRUD 操作可为空（当 `allowTableInfo=true`），但必须有至少一项能力：CRUD 操作集合非空或 `allowTableInfo=true`。CRUD 操作必须是数据源当前 CRUD 上限的子集，`allowTableInfo` 必须在数据源允许时才能为 true。
- 授权表在保存时规范化并持久化；解析失败、歧义或不存在时拒绝保存。不能只做字符串前缀或默认 schema 猜测。
- 同一用户/数据源已有当前授权时，新创建返回冲突，不覆盖旧行。
- 创建成功写管理审计，与授权插入同事务。

### 5.2 编辑

- 只有当前有效授权可编辑；通过版本号做乐观检查，版本不匹配返回 409 `VERSION_CONFLICT`。
- 只能修改表集合、CRUD 操作集合和 `allowTableInfo`；用户、数据源不变；修改后仍必须至少有一项能力。
- 编辑能力字段是补丁语义：省略/JSON null 的 `allowedOperations` 保留现有 CRUD 集合，显式 `[]` 清空；省略/JSON null 的 `allowTableInfo` 保留现有值，显式 false 关闭。最终配置在事务内与锁定的当前授权合并后，再检查至少一项能力和数据源上限；不能用事务外读取的过期原值覆盖新版本。
- 响应中的 `effectiveAllowedOperations`/`effectiveAllowTableInfo` 只有在授权未撤销、是当前指针、目标用户启用、数据源启用时才按“保存值 ∩ 数据源当前上限”计算；否则返回 `[]`/false。保存的 `allowedOperations`/`allowTableInfo` 始终原样返回。
- 编辑成功时，**该授权关联的所有用户 Token 在同一事务内失效**。首版规则是直接撤销这些 Token（`revoked_at`），不保留“改回原范围/重新开启 tableInfo 后恢复旧 Token”的语义；用户需要重新创建 Token。**Step 3 已通过 V8 的 `grant_id`/`grant_version` 实现该关联失效；Step 4 已把当前 owner/grant/version 交集接入数据面，并在 worker 开始前重查；Step 2 的验收仍只覆盖当时的授权版本/审计，不把该行为算作 Step 2 验收。**
- 编辑失败（例如表验证失败、操作超出数据源上限）必须整体回滚，不留下成功审计或部分改动。
- 页面必须在保存前提示“将使该授权下所有现有 Token 失效”。

### 5.3 撤销

- 撤销永久生效，清除当前授权指针；历史行、`allowTableInfo` 历史值保留。
- 撤销和关联用户 Token 撤销在同一事务内。
- 撤销后的授权不能重新启用；重新授权创建新的授权记录和新 id。
- 撤销操作写审计；不能把撤销授权伪装成“修改数据源上限”。

### 5.4 撤销后重新授权

- 旧用户 Token 指向旧授权 id 和旧版本；旧授权已撤销/无当前指针，旧 Token 即使数据库行存在也不能通过新请求。
- 重新授权新建授权行；不做旧 Token 的自动恢复、自动重新关联或复用。
- 当前首版选择“重新创建 Token”，不提供“重新授权 Token”这个模糊操作。

### 5.5 用户停用、启用和删除

- 用户停用沿用现有会话/refresh 失效逻辑，同时撤销该用户归属的所有用户 Token。
- 重新启用用户不恢复已撤销的用户 Token；旧 Token 仍不可用，用户必须重新创建。
- 用户物理删除当前不存在；本版不新增。若未来增加物理删除，必须限制为显式迁移操作，不能级联删除历史授权/Token/审计。
- 管理员 Token 没有用户归属；停用创建该 Token 的管理员不自动撤销它，创建人只作为审计信息（已确认）。

### 5.6 数据源停用、上限调整和删除

- 数据源停用沿用现有行为：请求失败、队列取消、连接池退役；不自动改写授权或 Token 行。重新启用后，在授权和数据源上限仍满足时恢复调用。
- 数据源操作上限及 `allowTableInfo` 调整是数据源的全局能力变化，不等同于撤销用户授权。旧 Token/旧 API Key 立即按新的 CRUD 上限/tableInfo 开关执行；不静默修改用户授权内容。
- 数据源物理删除继续受现有引用检查约束；新增 `data_source_grant` 历史/当前授权引用和外键。存在任何授权（含已撤销历史）或 Token/API Key 引用时，数据源不能删除，返回 `DATASOURCE_IN_USE`；管理员使用停用而非删除。数据源删除不级联删除授权/Token。
- 引用检查之后、DELETE 之前若有并发 Token/授权插入，外键继续保护数据；删除操作必须把该数据库竞争映射为 409 `DATASOURCE_IN_USE`（Step 2 已补映射和受控测试），不能变成 500 或静默成功。

### 5.7 在途请求

- 排队任务在 worker 开始时按现有链重新读取 Token、授权、用户和数据源；撤销授权/停用用户后，尚未开始的排队任务必须拒绝，目标库不得写入。
- 已经执行或已经提交的事务不承诺被撤销操作强行回滚。
- 不引入 JVM 表锁、全局串行锁、请求状态机或自动重试来实现权限收缩。

## 6. Token 归属、类型和历史兼容

### 6.1 三种信息的职责

- 创建人：审计记录中的操作者，不是权限来源。
- 归属用户：用户 Token 的权限控制依据；管理端创建/轮换时不得从请求任意指定或修改。
- 关联授权：用户 Token 的权限来源；记录授权 id 和创建/轮换时的授权版本。

### 6.2 归属类型

- `owner_type=ADMIN`：管理员 Token；没有归属用户、授权 id 或授权版本。历史 ADMIN 创建的 Token 和新建的管理员 Token 都是此类。
- `owner_type=USER`：用户 Token；必须有归属用户、授权 id、授权版本、数据源；归属用户由服务端登录身份或已有用户 Token 决定。
- 不允许把创建人自动等同于归属用户；不允许客户端在用户 Token 创建/更新时指定/修改归属类型或归属用户。
- 不因一个管理员改角色，就把其创建的 Token 改成 USER 类型。

### 6.3 用户 Token

- 只能通过 USER 自助接口创建；服务端从登录会话取得用户 id，再取该用户当前有效授权，校验所选数据源/表/操作。
- 创建时保存归属用户、授权 id、授权版本；授权版本来自当时锁定的授权行。
- 标签/名称、输入插件、允许表、允许操作、允许查看表结构 `allowTableInfo`、启用状态、过期时间沿用现有 Token 语义；用户自助输入插件固定 `json`。允许只开启 table-info 而没有任何 CRUD 操作。
- 用户 Token **不改变归属/数据源/关联授权**；修改这些需要撤销后重新创建。
- 轮换新建 Token 行，继承归属用户、授权和当前有效配置；重查授权、用户、数据源；旧 Token 在新 Token 创建成功的同一事务中撤销。
- ADMIN 管理端继续沿用 V1.1 的 `DELETE /api/admin/tokens/{id}` 表示撤销、`POST .../delete` 表示软删除；USER 侧新接口以 `POST /api/me/tokens/{id}/revoke` 表示撤销、`POST /api/me/tokens/{id}/delete` 表示软删除。归档表与历史调用日志保持。

### 6.4 管理端对用户 Token

ADMIN 可以查看、编辑配置范围、轮换、撤销和软删除用户 Token，管理端列表增加归属用户展示/筛选。不能通过管理端请求创建“归属于另一个用户”的 Token，也不能修改归属类型、归属用户、关联授权、数据源（用户 Token 的数据源/授权固定）。管理端创建 Token 始终是 `owner_type=ADMIN`。管理员轮换用户 Token 时，新 Token 继承归属用户/授权，创建人记为管理员审计操作者。管理端编辑/轮换用户 Token 时，`allowTableInfo` 必须仍属于授权和数据源；历史 Token 不因 V1.2 自动获得该能力。

### 6.5 历史兼容

- 迁移后所有现有 `api_token` 行：`owner_type=ADMIN`、`owner_user_id=NULL`、`grant_id=NULL`、`grant_version=NULL`、`allow_table_info=false`（**历史 Token 不自动获得 table-info**）。
- 不将历史 ADMIN Token 分配给任何 USER；V2 从 `api_key` 复制来的 `api_token` 行同样保持 ADMIN。
- V1.1 已归档的 Token 行仍是 ADMIN，归档语义不变。
- 旧 `/api/insert` 和 `api_key` 不增加归属用户；保持旧数值响应。
- 数据源操作上限对历史管理员 Token 和旧 API Key 生效；默认全部 CRUD 使历史调用不因升级突然中断。
- 历史/默认 `data_source.allow_table_info=false`；任何在 table-info 功能之前存在的 `data_source_grant.allow_table_info=false`（V1.2 授权表为新表，若后续引入过历史行则同样回填 false）；三者默认 false，不自动扩大既有范围。

## 7. 数据库增量方案（只设计，不创建 SQL）

### 7.1 迁移边界

- 保持 `V1`～`V6` 原样。新增迁移从 `V7` 开始，计划拆为：
  - `V7`：数据源 CRUD 上限/`allow_table_info` + 用户授权（历史表 + 当前指针表，含一致性复合外键）。
  - `V8`：Token 归属类型/归属用户/授权关联/授权版本/`allow_table_info` + 约束/索引/历史回填。**Step 3 已实现：`owner_type`、`owner_user_id`、`grant_id`、`grant_version`、`allow_table_info`；`ADMIN/USER` 形态 CHECK、双 FK 与 `(grant_id,owner_user_id,data_source_id)` 复合 FK、能力 CHECK、两个索引；历史行回填 ADMIN 且 table-info=false。**
- 实际文件名和顺序以各步实现时冻结为准；本步骤不生成迁移文件。
- H2（MySQL 模式）和真实 MySQL 都必须验证迁移、回填、约束、外键和并发；不能只验证 H2。

### 7.2 `data_source`

新增：

```text
allowed_operations_json  VARCHAR(255) NOT NULL
allow_table_info         BOOLEAN NOT NULL DEFAULT FALSE
```

- 迁移回填 `allowed_operations_json` 为 `["INSERT","SELECT","UPDATE","DELETE"]`；`allow_table_info` 回填/默认为 **false**。
- V7 的 `CHECK` 只做 `allow_table_info = TRUE OR allowed_operations_json <> '[]'` 字面保护，不解析 JSON、不验证枚举/重复/顺序/子集；它不能替代应用层严格校验，文档不把该 CHECK 描述成语义校验。
- 现有 `version` 继续用于数据源乐观锁，不新增第二个数据源版本。
- API 请求/响应新增 `allowedOperations`、`allowTableInfo`；详见 API 契约。
- 新建未提供 `allowedOperations` 时默认全部四种，`allowTableInfo` 默认 false；CRUD 集合与 `allowTableInfo` 至少一项必须为真，否则 400。

### 7.3 `data_source_grant`（历史授权）

```text
id                      BIGINT PK AUTO_INCREMENT
user_id                 BIGINT NOT NULL  FK sys_user(id)
data_source_id          BIGINT NOT NULL  FK data_source(id)
allowed_tables_json     TEXT NOT NULL
allowed_operations_json VARCHAR(255) NOT NULL
allow_table_info        BOOLEAN NOT NULL DEFAULT FALSE
version                 BIGINT NOT NULL DEFAULT 0
revoked_at              TIMESTAMP NULL
created_at              TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
updated_at              TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
```

- 创建/更新时间是实体字段；操作者、来源 IP、traceId 由同事务写入 `admin_audit_log`，不重复伪造“创建人”列。
- 历史行永不物理删除；重新授权产生新行。
- `user_id`/`data_source_id` 在授权生命周期中不变；编辑只改表、CRUD 操作、`allow_table_info` 并递增版本。
- 至少一项能力：`allowed_operations_json` 非空或 `allow_table_info=true`；应用校验，H2/MySQL 验收覆盖。数据库 `CHECK (allow_table_info = TRUE OR allowed_operations_json <> '[]')` 只是基础字面约束，不解析/不保证 JSON 合法性、枚举、重复值、顺序或子集关系；这些仍由服务端严格校验。
- 索引：`(user_id, revoked_at)`、`(data_source_id, revoked_at)`；当前指针表见下。
- `(id, user_id, data_source_id)` 建立唯一索引，供 Token 复合外键和当前指针复合外键使用。

### 7.4 `data_source_grant_current`（当前授权指针）

```text
user_id          BIGINT NOT NULL
data_source_id   BIGINT NOT NULL
grant_id         BIGINT NOT NULL UNIQUE
created_at       TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
PRIMARY KEY (user_id, data_source_id)
FOREIGN KEY (grant_id) REFERENCES data_source_grant(id)
FOREIGN KEY (grant_id, user_id, data_source_id)
    REFERENCES data_source_grant(id, user_id, data_source_id)
```

- 主键从数据库层保证“同一用户/同一数据源最多一个当前有效授权”，不依赖“先查不存在再插入”。
- 撤销授权删除当前指针、在历史行写 `revoked_at`；重新授权插入新历史行并替换指针。
- 历史表 `data_source_grant` 不需要用可空唯一列去模拟当前唯一性；当前/历史的分离在 H2 和 MySQL 上语义一致。
- 保留 `grant_id` 唯一；新增 `(grant_id, user_id, data_source_id)` 复合外键指向 `data_source_grant(id, user_id, data_source_id)`。只校验 `grant_id` 存在不足以满足一致性：复合外键保证当前指针里的用户、数据源与该授权行一致，不能把 A 用户的指针指向 B 用户或另一数据源的授权。
- `data_source_grant` 的 `(id, user_id, data_source_id)` 唯一索引是 Token 与当前指针两个复合外键的共同被引用键；H2 和 MySQL 都必须拒绝不一致指针。

### 7.5 `api_token`

新增：

```text
owner_type        VARCHAR(16) NOT NULL DEFAULT 'ADMIN'   -- ADMIN / USER
owner_user_id     BIGINT NULL FK sys_user(id)
grant_id          BIGINT NULL FK data_source_grant(id)
grant_version     BIGINT NULL
allow_table_info  BOOLEAN NOT NULL DEFAULT FALSE
```

约束/索引：

- `owner_type` 只允许 `ADMIN`/`USER`（数据库 CHECK + 应用校验）。
- `ADMIN`：`owner_user_id`、`grant_id`、`grant_version` 必须同时为 NULL。
- `USER`：`owner_user_id`、`grant_id`、`grant_version` 必须同时非 NULL。
- 为 `api_token(grant_id, owner_user_id, data_source_id)` 建复合外键指向 `data_source_grant(id, user_id, data_source_id)`，保证 Token 的归属用户、授权和数据源一致，而不是只做应用层拼接。
- `owner_user_id` 外键；使用者停用/删除影响见第 5 节。
- 现有 Token 全量回填为 ADMIN、`allow_table_info=false`；不得把历史 ADMIN Token 随机分配给用户，也不得自动赋予 table-info。
- 至少一项能力：Token 的 CRUD 操作集合非空或 `allow_table_info=true`；允许 `allowed_operations_json='[]'` 且 `allow_table_info=true`。
- V6 归档表不修改；Token 行归档后保留归属/授权/版本/`allow_table_info` 历史。
- `api_token` 不新增 `created_by` 列；创建人由审计记录保存。归属用户不是创建人。
- 不引入 token `version` 列；现有 Token 写操作继续用行锁。授权版本属于授权和 Token 的关联字段。

### 7.6 不修改/不只改的边界

- 不修改 `api_key` 归属（旧接口仍为全局管理员资源）；只增加数据源操作上限约束。
- 不修改 `data_call_log` 表结构；历史日志继续通过 `token_id` 关联 Token，Token 行/归档保留。table-info 调用使用现有 `data_call_log.operation='TABLE_INFO'`，样本/DDL/结构内容不进日志；日志缺 owner/catalog/schema 的既有缺口不作为 V1.2 的迁移范围。
- 不修改 `sys_user` 的物理删除能力；只增加用户 Token 失效语义。
- 不修改 `endpoint_template`；Token 的 `source_endpoint_template_id` 保持现有未启用状态。
- 不修改 `V1`～`V6`；不在历史迁移文件中追加 SQL。

### 7.7 数据关系图

```mermaid
erDiagram
    sys_user ||--o{ data_source_grant : "被授权"
    data_source ||--o{ data_source_grant : "授权目标"
    sys_user ||--o{ data_source_grant_current : "当前授权"
    data_source ||--o{ data_source_grant_current : "当前授权"
    data_source_grant ||--o| data_source_grant_current : "当前指针"
    sys_user ||--o{ api_token : "owner_user_id (USER Token)"
    data_source ||--o{ api_token : "data_source_id"
    data_source_grant ||--o{ api_token : "grant_id (USER Token)"
    api_token ||--o| api_token_archive : "软删除标记"
    data_call_log }o--o| api_token : "token_id (逻辑关联，无 FK)"
    data_source ||--o{ api_key : "旧 API Key（无归属）"
```

文字关系：

- `sys_user` 1—N `data_source_grant`；`data_source` 1—N `data_source_grant`。授权历史永不删除。
- `data_source_grant_current` 主键 `(user_id, data_source_id)`，`grant_id` 唯一并指向历史表中的当前行；新增 `(grant_id, user_id, data_source_id)` 复合外键指向历史表 `(id, user_id, data_source_id)`，确保指针的用户/数据源与授权一致；撤销删除指针、保留历史。
- `api_token` 的 `owner_user_id` 指向 `sys_user`（仅 USER Token）；`grant_id` 与 `owner_user_id`、`data_source_id` 组合校验授权归属；ADMIN Token 的这三个字段为空。
- `api_token` 的 `data_source_id` 指向数据源；归档使用现有 `api_token_archive`，不删除 Token 行。
- `data_call_log.token_id` 是历史日志的逻辑关联，当前没有物理 FK；Token 行和归档保留历史。
- `api_key` 是旧凭据平面，仍只有 `data_source_id`，没有 owner/grant；数据结构不变，只受数据源操作上限约束。

## 8. 权限判断流程

### 8.1 管理端创建管理员 Token / 管理用户 Token

1. 服务端认证 ADMIN 会话（不是机器 Token）。
2. ADMIN Token 创建：只在 `/api/admin/tokens` 创建 `owner_type=ADMIN`，不查询用户授权；校验数据源存在/启用、数据源当前 CRUD 上限/`allowTableInfo`、输入插件支持的操作，并至少保留一项能力。管理员 Token 的表仍按 V1.1 的 Token 配置语义在运行时通过真实元数据解析，不在本版额外改变其创建校验。
3. 管理端编辑/轮换用户 Token：先读取已有 Token 的归属用户/授权，按 `数据源（如依赖）→ 用户 → 授权 → Token` 顺序加锁；重新检查归属用户启用、授权仍为当前有效、授权版本匹配，再校验表/CRUD 操作/`allowTableInfo` 属于授权和数据源上限，且至少保留一项能力。不能改归属类型、归属用户、关联授权或数据源；只能在该授权范围内修改配置、轮换、撤销或软删除。
4. ADMIN 不能通过管理端创建归属他人的 Token，也不能把 ADMIN Token 改成 USER Token；请求中的归属字段一律不接受。
5. 成功写同事务审计；失败回滚业务并写失败审计（ADMIN 失败记录沿用现有审计拦截器）。

### 8.2 USER 自助创建/更新/轮换

1. 服务端要求 `/api/me` 会话已登录、角色 USER 且 `mustChangePassword=false`；从会话取得当前用户 id（绝不读取请求中的 `userId`）。
2. 读取用户当前有效授权；无授权返回拒绝。
3. 校验请求数据源、表、CRUD 操作和 `allowTableInfo`；表解析到真实物理对象；操作/能力属于授权和数据源上限；至少拥有一项能力。
4. 按 `用户 → 授权 → Token` 的锁顺序取得行锁，重新检查用户启用、授权有效性、授权版本。
5. 写入/更新/轮换 Token；轮换时旧 Token 撤销；同事务写审计。
6. 明文只在创建/轮换响应出现一次，不写日志/审计。

### 8.3 数据执行（关键）

当前执行链已做 token 重读、DS/插件检查、操作检查、真实表解析；V1.2 在其上增加：

1. worker `authenticateById` 之后，解析 Token 的归属类型/归属用户/授权 id/授权版本。
2. 用户 Token：重新读取归属用户（必须启用）和当前授权（必须有效、当前指针指向同一授权、Token 保存的授权版本等于当前版本）。
3. 计算有效操作：`DS 上限 ∩ 授权操作 ∩ Token 操作 ∩ 插件支持操作`。
4. 计算有效表：`授权表 ∩ Token 表`；两边必须先经 `PhysicalTableResolver` 规范化到真实 `PhysicalTableKey(catalog,schema,table)` 后求交，不能直接比较原始 JSON/字符串。有效表再交给 `PhysicalTableResolver` 按真实元数据解析请求 TableIdentity。
5. 数据源必须存在且启用；数据源停用/删除沿用现有错误和队列取消流程。
6. 排队任务在 worker 开始前执行以上检查；已经开始的请求不新增中止后回滚承诺。

### 8.4 旧 `/api/insert`

`ApiKeyService.authenticateById` 后，继续重读允许表和数据源；新增数据源操作上限的 INSERT 检查。无归属用户/授权校验。错误仍走旧数值合同。

### 8.5 管理员元数据接口

现有 `/api/admin/datasources/{id}/tables`、`/columns` 仍仅 ADMIN 可用，继续返回全部可见元数据；不把它暴露给 USER。新增 `/api/me` 元数据接口只返回当前授权表/列。

### 8.6 `POST /api/v1/table-info`

**Step 4 已实现；以下为冻结契约。**
这是独立的数据面元数据入口，不是 `/api/v1/data` 的 CRUD operation：

- 认证：机器 Token（`Authorization: Bearer igt_...`）；不接受 ADMIN/USER 会话，也不接受旧 `X-API-Key`。
- 权限：Token 必须有效、未撤销、未过期、归属用户启用、授权当前有效且版本匹配；最终 `effectiveTableInfo=true`。不要求也不由 SELECT/INSERT/UPDATE/DELETE 推导。
- 请求表必须落在有效表集合内，并沿用 `PhysicalTableResolver` 做真实元数据解析；表不存在或无权访问使用同一响应，避免探测。
- 响应返回：解析后的表身份、结构化列（沿用现有列元数据并增加主键标记）、主键列表、参考 DDL、`ddlSource`、`ddlExact`、`includeSample`、样本（如请求）、以及**本次凭据的最终有效权限**（最终 CRUD 操作集合、`allowTableInfo`、有效表集合）。
- `includeSample=true` 额外要求最终有效 `SELECT`；没有 SELECT 时整个请求拒绝，不能只返回结构。样本最多 10 行，不能传任意列/where/limit/SQL；使用现有响应预算、有界文本读取和 statement timeout。未请求样本时不执行任何目标数据读取（元数据/DDL 读取除外）。
- 参考 DDL：优先从目标方言读取原生 DDL（`ddlSource=DATABASE`，`ddlExact=true`）；只有目标方言/驱动明确不支持或无 DDL 结果时，才由 JDBC 元数据生成参考 DDL（`ddlSource=JDBC_METADATA`，`ddlExact=false`）；两者都不可用则 `ddlSource=NONE`、`ddl=null`、`ddlExact=false`。**回退不得吞掉超时、查询取消、连接中断/断开、权限或目标库执行错误；这些错误按现有超时/取消/连接/目标错误语义传播，不能伪装成 `ddlSource=NONE` 或元数据参考 DDL。** DDL 只读展示，不能执行；不作为可执行迁移来源。
- 整个 table-info 响应（结构化列、主键、DDL、样本、最终权限）受统一的响应大小预算约束；DDL 生成本身也受长度上限和读取预算限制，不能只限制样本。超预算返回现有有界错误，不能截断成不完整但看似成功的 DDL。
- 执行链：使用同一接收准入/请求体内存预算、`DataExecutionPool` 的全局/单源许可和排队、`DeferredResult`、执行预算、statement timeout、数据源停用队列取消；worker 开始前重查 Token/用户/授权/数据源；不新增第二套池或调度。table-info 请求的 JSON 由专用解析器解析，不使用输入插件的 CRUD 解析。
- 日志：`data_call_log` 记录 `operation=TABLE_INFO`、表名、状态、样本返回行数、队列/执行耗时和脱敏错误；不记录 DDL、列清单或样本值。成功/失败不写管理审计。table-info 正常响应中的最终权限由当前快照计算，不额外返回连接信息。
- 错误：未认证/Token/用户/授权失效 401；无 tableInfo、表不存在/无权、includeSample 无 SELECT 统一 403（其中样本权限错误不泄漏其他表）；请求格式 400；数据源停用/不可用按现有数据面语义 422/503；队列 429/504 等沿用现有有界错误。`TOKEN_CONFIG_CHANGED` 沿用 worker 排队后 DS/插件变化语义。

## 9. 并发、锁顺序和事务

### 9.1 统一锁顺序与元数据校验边界

事务内涉及多层资源时，**只能按下图的相对顺序加锁，省略不适用的层，不能反向或重排**：

```text
data_source（如依赖/修改）
→ sys_user（如涉及归属用户）
→ data_source_grant_current
→ data_source_grant
→ api_token（按 id 升序）
```

关键规则：

- 所有授权编辑/撤销都先锁归属用户行，再锁当前指针/授权行，再按 id 锁关联 Token；不再写成“授权 → Token”。授权创建也先锁归属用户，再锁当前指针/授权。
- 用户 Token 创建/编辑/轮换遵循 `用户 → 当前指针/授权 → Token`；涉及数据源当前上限/`allowTableInfo` 时数据源行在最前。
- ADMIN Token 没有用户/授权层，只锁 `数据源 → Token`；更换数据源时按数据源 id 升序锁源。
- Token 单独撤销/软删除只锁 Token；不持有用户/授权。管理端用户 Token 操作仍遵循用户→当前指针→授权→Token。
- 用户停用/启用使用既有最后管理员锁（`AdminMembershipGuard`）后再锁用户，停用时按 id 锁该用户 Token；角色变更只按既有用户保护，不改变/撤销机器 Token。最后管理员锁不是授权/Token 锁顺序的一部分，不能在被数据源/授权写路径反向获取。
- 同批 Token 一律按 id 升序加锁，授权更新/撤销和用户停用都使用这个顺序。
- `data_source_grant_current` 与 `data_source_grant` 的复合外键保证当前指针的用户/数据源/授权一致；锁顺序不替代该约束。

元数据校验边界：

- 授权创建/编辑需要读取目标 JDBC 元数据、验证表存在并规范化物理身份：**校验在元数据库行锁之外完成**。先读取数据源当前快照/版本、目标元数据并解析；随后开启事务，按上述顺序加锁，只做元数据版本/状态重查和写入。
- 数据源连接池准备/连接测试、table-info/data 的目标元数据/DDL/样本查询也都不在元数据库行锁内执行；不能把目标库网络等待放进持锁事务。
- 授权创建/编辑的锁外校验之后，提交前必须重查：数据源 `version`、启用状态、CRUD 上限、`allowTableInfo`；目标用户是否存在/启用/角色；当前授权是否仍为空/仍是同一授权、版本与当前指针；Token 状态（如涉及）；全部通过才提交。目标表元数据不在锁内重查。
- Token 创建/编辑/轮换在锁外读取/校验请求和目标授权/数据源，提交前按锁内重查数据源/用户/授权/Token 版本与状态；用户 Token 只依赖授权中的规范表身份，创建/编辑不在锁内再查目标表元数据。
- 管理员 Token 创建/编辑不在锁内重查目标表元数据；owner 为空，不做用户授权检查；管理员 Token 可更换数据源时按数据源 id 排序加锁。
- **目标表结构/对象在锁外校验后仍可能被目标库改变**：本设计不假装目标库有可与元数据事务一起锁定的版本。授权/Token 保存规范表身份，执行/table-info 时重新按目标 JDBC 元数据解析；表被删除、改名或类型变化时按现有规则拒绝或读取失败，而不绕过授权。

版本/状态变更结果（提交前发现时）：

| 变更 | 结果 |
|---|---|
| 数据源 `version`/CRUD 上限/`allowTableInfo` 改变 | ADMIN 授权/管理员 Token 配置：409 `VERSION_CONFLICT` 或 409 `TOKEN_CONFIG_CHANGED`（按接口语义）；USER Token 配置：409 `TOKEN_CONFIG_CHANGED`；数据源停用：422 `DATASOURCE_DISABLED` |
| 目标用户被停用/角色改变 | 用户 Token 创建/轮换：401 `UNAUTHENTICATED` 或 403 `FORBIDDEN`（按会话/归属路径）；新建授权目标角色变化：400 `VALIDATION_ERROR`；停用事务撤销用户 Token |
| 授权版本/当前指针/撤销状态变化 | 授权编辑/撤销：409 `VERSION_CONFLICT` 或 `GRANT_REVOKED`；用户 Token 创建/轮换：409 `TOKEN_CONFIG_CHANGED` 或 403 `FORBIDDEN`；已撤销的旧 Token 不再执行 |
| Token 自身状态变化 | 409 `TOKEN_REVOKED`/`TOKEN_EXPIRED`，已归档 404；用户 Token 归属/授权不匹配时按无权限处理 |
| 目标表结构在锁外校验后变化 | 不在提交前锁目标库；运行时重新解析，无法解析则拒绝；不产生绕过授权的有效执行 |

### 9.2 操作矩阵

| 操作 | 锁外读取/目标元数据 | 事务内锁顺序 | 目标元数据在锁内？ | 提交前重查 | 主要结果 |
|---|---|---|---|---|---|
| 数据源创建 | 无目标表元数据；可做连接测试/池准备 | 插入 `data_source`（现有版本 0） | 否 | 无/插入唯一 | 400/409；新源默认四项 CRUD、tableInfo=false |
| 数据源更新/上限/tableInfo | 读 DS；池准备/连接测试在锁外 | 锁 `data_source` | 否 | `version`/字段 | 409 `VERSION_CONFLICT`；停用 422 |
| 数据源删除 | 读 DS；在锁后做引用计数 | 锁 `data_source`；引用计数/FK | 否 | 引用计数/FK | 409 `DATASOURCE_IN_USE` |
| 授权创建 | 读 DS/用户/当前授权；**目标表元数据在锁外** | DS → 用户 → 当前指针 → 授权/当前插入 | 否 | DS 版本/状态；用户存在/角色；无当前授权 | 409 `ALREADY_EXISTS`/`VERSION_CONFLICT`；400/422 |
| 授权编辑 | 读 DS/用户/当前/授权；**目标表元数据在锁外** | DS → 用户 → 当前指针 → 授权 → Tokens(id) | 否 | DS 版本/状态；用户；授权版本/当前；Token 行 | 409 `VERSION_CONFLICT`/`GRANT_REVOKED`；403/400/422 |
| 授权撤销 | 读用户/当前/授权；无目标元数据 | 用户 → 当前指针 → 授权 → Tokens(id)（不需要 DS 状态） | 否 | 当前指针/授权版本；Token 行 | 409 `VERSION_CONFLICT`/`GRANT_REVOKED` |
| 用户 Token 创建 | 读 DS/用户/授权；无目标表元数据（授权表为规范身份） | DS → 用户 → 当前指针 → 授权 → 插入 Token | 否 | DS 版本/状态；用户启用/角色；授权当前/版本；Token 不存在 | 403/401/409 `TOKEN_CONFIG_CHANGED`；422 |
| 用户 Token 编辑 | 读 token/DS/用户/授权 | DS → 用户 → 当前指针 → 授权 → Token | 否 | DS 版本/状态；用户；授权当前/版本；Token 状态 | 409 `TOKEN_CONFIG_CHANGED`/`TOKEN_REVOKED`；403 |
| 用户 Token 轮换 | 读 token/DS/用户/授权 | DS → 用户 → 当前指针 → 授权 → 旧 Token → 新 Token | 否 | 同上；旧 Token 未撤销/未过期 | 409 `TOKEN_*`/`TOKEN_CONFIG_CHANGED`；403 |
| Token 撤销/软删除 | 读 token/归属（用户侧只查自己） | Token(id) | 否 | 归属/撤销/归档状态 | 404/409 `TOKEN_REVOKED`/`TOKEN_NOT_REVOKED` |
| ADMIN Token 创建/编辑/轮换 | 读 DS/token；无目标表元数据 | DS（按 id 排序）→ Token | 否 | DS 版本/上限/tableInfo；Token 状态 | 409 `TOKEN_CONFIG_CHANGED`/`TOKEN_REVOKED`；422 |
| 用户停用/角色变更 | 读用户/最后管理员；无目标元数据 | 既有 `AdminMembershipGuard` → 用户；停用再 → Tokens(id) | 否 | 最后管理员计数；用户状态；Token 行 | 停用撤销用户 Token；409 `LAST_ADMIN` 等 |
| `/api/v1/data`、`/api/v1/table-info` | 入口/worker 重读 token/owner/grant/DS；目标元数据/DDL/样本在锁外；不开启元数据行锁事务 | 不持元数据库行锁；只读快照后使用目标连接/池 | 否 | worker 开始前重查 token/用户/授权/DS；不重查目标表结构 | 401/403/409 `TOKEN_CONFIG_CHANGED`/422/503；队列 429/504 |
| 列表/详情/只读查询 | 无写锁；读快照 | 无 | 否 | 无 | — |

> 说明：矩阵中的“DS”锁是配置写事务对数据源行的短锁；目标表元数据校验、连接测试/池准备和 table-info 的元数据/DDL/样本均在锁外。数据源删除/更新、配置写之间的数据源互斥由 `data_source` 行锁/版本和现有引用约束保证；目标库结构变化不是元数据权限版本，按运行时重新解析处理。

### 9.3 竞态结果

| 并发 | 处理 |
|---|---|
| 两个 ADMIN 同时创建同一用户/数据源授权 | `data_source_grant_current` 主键/唯一约束只允许一个成功；另一个 409，不会出现双当前授权 |
| 两个 ADMIN 同时编辑同一授权 | 版本检查 + 授权行锁；一个成功，另一个 409 `VERSION_CONFLICT` |
| 授权编辑/撤销与用户 Token 创建/轮换并发 | 授权行锁串行化；先提交的编辑会撤销已存在的 Token，后提交的创建看到新版本/撤销；已创建但随后被编辑撤销的 Token 不以新权限生效 |
| 授权编辑后改回原范围 | 版本递增且旧 Token 已撤销，旧 Token 不恢复 |
| 授权撤销与重新授权 | 历史行保留、当前指针替换；旧 Token 的旧 grant id 不指向新授权 |
| 用户停用与 Token 创建/轮换 | 用户行锁；停用提交后新 Token 不能创建/轮换成功；已创建 Token 被同一停用事务撤销 |
| Token 创建/轮换与数据源上限收缩 | 运行时不放行已移除操作；创建/更新会拒绝超出当前上限的操作；并发窗口的已创建 Token 仍受运行时交集限制 |
| 用户 Token 编辑与授权编辑并发 | 授权编辑撤销旧 Token；Token 编辑不能绕过授权版本，最终 Token 不得在授权撤销后继续执行 |
| 管理员自改角色与管理员 Token | 不自动改归属类型；管理员 Token 仍是 ADMIN；创建人只是审计信息 |

### 9.4 事务边界

- 授权创建/编辑/撤销 + 关联 Token 失效 + 成功审计：同一个事务。失败回滚授权和业务数据，由审计拦截器写独立 FAILED 记录。
- Token 创建/更新/轮换/撤销/软删除 + 成功审计：同一个事务；现有 `ApiTokenService` 的事务模式沿用。
- 用户停用/启用 + 用户 Token 撤销 + 用户状态审计：同一个事务。
- 失败审计使用独立事务，不能被业务回滚吞掉。
- 数据面执行仍按现有每请求事务/非事务策略执行；不因权限检查添加全局锁或重试。

### 9.5 不做

- 不引入 JVM 表锁、全局串行锁、跨实例分布式锁或请求状态机。
- 不为了让权限变化取消已执行 SQL；不承诺强行回滚已经提交的事务。
- 不增加自动写重试；权限拒绝返回明确错误，客户端不得把 403/401 当成功。

## 10. 审计与可观测性

- 新增管理审计动作：`DATA_SOURCE_GRANT_CREATE`、`DATA_SOURCE_GRANT_UPDATE`、`DATA_SOURCE_GRANT_REVOKE`；对象类型 `data_source_grant`；摘要包含目标 userId、数据源、版本、CRUD 能力、`allowTableInfo` 和表数量，不包含密码、JDBC URL 或 Token 明文。**Step 3 已加入 `userTokensRevoked`（本次新撤销的用户 Token 数），`USER_UPDATE` 同样加入；ADMIN Token 不计入。**
- ADMIN 对用户 Token 的编辑/轮换/撤销/删除沿用 `TOKEN_*` 动作，摘要增加归属用户/授权信息；创建人记为 ADMIN。
- USER 自助 Token 操作写入同一审计表，操作者记为 USER（已确认；实现时扩展 `/api/me/**` 审计上下文，记录真实 actor/IP/trace）。失败/未通过认证的请求按现有语义记录；登录/认证失败不伪造业务成功。
- 用户停用/启用沿用 `USER_UPDATE`，摘要补充失效的用户 Token 数量；角色/停用与 Token 失效同事务。
- 数据源上限变化沿用 `DATASOURCE_UPDATE`，摘要补充 CRUD 允许操作集合和 `allowTableInfo`；不把数据源上限修改冒充授权撤销。
- 既有 `data_call_log` 不加 owner/catalog/schema；调用日志继续通过 token id 关联，Token 行和归档保留。table-info 使用 `data_call_log.operation=TABLE_INFO`，只记录表/状态/样本返回行数/队列与执行耗时/脱敏错误；不记录 DDL、列清单、样本值、Token 或连接信息。
- 日志、审计和响应均不得返回密码、完整 JDBC URL、Token hash、Token 明文或连接用户名；table-info 的 DDL/样本只进入正常响应，不进入调用日志或管理审计。

## 11. 页面结构

```text
ADMIN：
  用户与授权
    ├─ 用户管理          （保留现有创建、角色、停用、重置密码）
    └─ 数据源授权        （选择用户 → 当前/历史授权 → 新增/编辑/撤销）
  数据源管理             （新增 CRUD 允许操作上限和“允许查看表结构”）
  访问 Token             （新增归属用户/类型、table-info 能力和有效权限展示/筛选）
  其余现有管理页

USER：
  我的数据源             （只有当前有效授权；名称、允许表、允许操作、table-info；不含 JDBC/密码/用户名）
  我的 Token             （只有自己的 Token；创建/编辑/轮换/撤销/软删除）
  修改密码 / 退出
```

数据源授权页：

- 选择用户后显示当前授权，支持切换历史；新增/编辑/撤销。
- 表、CRUD 操作和 `allowTableInfo` 只能从数据源当前元数据和允许能力中选择；表必须经过真实元数据解析；允许只有 table-info、没有 CRUD 操作的授权。
- 编辑保存前明确提示会使该授权下所有用户 Token 失效。
- 撤销是永久撤销，不提供恢复按钮；重新授权走新增。

Token 页面（ADMIN 与 USER 共用行为、不同数据范围）：

- 保留 V1.1 的状态筛选（默认有效、已撤销、全部）、名称/数据源筛选、单个/批量软删除、100 个/批、行锁按 ID 排序、全批回滚。
- ADMIN 增加归属用户/归属类型筛选；USER 只显示自己。
- 创建/编辑对话框在 USER 侧只能选当前授权数据源、授权表、授权 CRUD 操作和 `allowTableInfo`，输入插件固定 `json`；在 ADMIN 侧管理员 Token 不选用户授权。CRUD 操作可以为空但必须开启 table-info；历史上已存在 Token 不会默认勾选 table-info。
- 展示 Token 自身配置与当前有效范围（CRUD 操作、table-info、有效表）；数据源上限收缩后，不能把“生命周期有效”误显示为“拥有被移除的操作/能力”。用户 Token 的归属、数据源、关联授权在 UI 中只读。
- 本版不新增独立的 table-info 浏览器页面；table-info 是机器 Token 的数据面接口。管理端现有表/列浏览继续只给 ADMIN；USER 只能通过 `/api/me` 的授权表/列投影查看自己的范围。
- 一次性明文只在创建/轮换成功的响应显示一次，关闭即清除，不写入 localStorage/URL。

## 12. 兼容与升级策略

- 旧 `/api/admin/tokens`、`/api/admin/api-keys`、`/api/insert`、`/api/v1/data` 的路径和旧响应字段保持兼容；新增字段只追加。
- 现有 ADMIN Token 全部保留为 ADMIN，`allowTableInfo` 为 false；不自动分配、不自动失效（除非数据源停用/上限移除，或管理员显式撤销）。
- 旧数据源默认允许全部 CRUD、`allowTableInfo=false`；旧 API Key 继续按 INSERT 语义工作，直到数据源上限移除 INSERT，且不获得 table-info。
- 旧 `api_token` 的 `allowed_tables_json` 可能包含历史字符串或空数组；新逻辑读取/显示不能把历史数据当作新授权；管理员 Token 继续按现有解析规则。
- 新增字段默认值/回填必须让 V1.1 数据启动后行为不突变；历史 Token 不能因为新增 `allow_table_info` 字段自动获得 table-info。
- V1.1 的 Token 单个/批量软删除、归档历史、调用日志和审计关联不删除、不改写。
- 新增 `POST /api/v1/table-info` 是唯一新增的数据面 HTTP 入口；`/api/v1/data` 的请求/响应和旧 `/api/insert` 不改变。
- 用户角色变更不自动改变 Token 类型；用户停用只撤销其归属用户 Token，不撤销无归属的管理员 Token（已确认）。
- 数据源停用是暂停；重新启用后按当前权限恢复（已确认）。ADMIN Token 不因创建人停用/降级而自动撤销（已确认）。USER 页面不显示已撤销授权历史（已确认）。

## 13. 已确认的设计选择（review 答复）

以下 8 项已由 review 明确按默认方案推进，**不再作为待确认项**：

1. `/api/me/**` 仅 USER 可访问；ADMIN 使用 `/api/admin/**`。
2. 新建授权目标仅 USER；USER 被提升为 ADMIN 后已有授权/Token 保留，不新增自助 Token。
3. ADMIN 不代建用户归属 Token；可编辑/轮换/撤销/软删除用户 Token，不能改归属/授权/数据源。
4. USER 自助 Token 操作写入同一 `admin_audit_log`，记录真实 actor。
5. 用户 Token 输入插件固定 `json`。
6. 数据源停用是暂停；重新启用后按当前权限恢复已有用户 Token。
7. ADMIN Token 不因创建人停用或降级自动撤销。
8. USER 不展示已撤销授权历史；历史在 ADMIN 授权页。

本轮 review 修复新增冻结：

- 三层 `allowTableInfo` 独立权限，历史数据源/授权/Token 默认 false，历史 Token 不自动获得；允许只有 table-info 的授权/Token，至少一项能力；`includeSample` 需要 SELECT，最多 10 行，无 SELECT 整请求拒绝；统一不存在/无权响应；返回最终有效权限；结构化列/主键/参考 DDL/`ddlSource`/`ddlExact`；复用有界调度/预算/排队重查/脱敏日志。
- `data_source_grant_current` 增加 `(grant_id, user_id, data_source_id)` 复合外键并保留主键/`grant_id` 唯一。
- 元数据校验在元数据库行锁外；锁内按统一顺序重查版本/状态；数据源/用户/授权/Token 改变的返回结果显式定义。
- 本版新增唯一数据面入口 `POST /api/v1/table-info`，不再声称“不新增数据面 HTTP 入口”。

## 14. 交付边界确认

- 本文件、API 契约和验收计划是 Step 1 全部产出；review 修复追加在 `6ae8609` 之后，没有创建 Java 类、Vue 组件、SQL 文件或修改运行中服务。
- 当前工作区在修复前为干净 `6ae8609`；本步骤只新增/更新 Markdown 文档。
- Step 2 数据源上限与 ADMIN 用户授权后端已通过 review；Step 3 已完成 V8、用户 Token 归属、USER 自助接口、关联失效、管理端兼容与 H2/MySQL/并发专项；Step 4 已完成统一运行时授权、排队后重查、`/api/v1/table-info`、受控 DDL/样本/预算/日志、旧接口 INSERT 上限与真实 MySQL 专项；Step 5 已完成 ADMIN 用户/授权/数据源能力/Token 归属页面、USER 我的数据源/我的 Token、角色路由、关联失效确认、中英手册和隔离浏览器验收，等待 review。Step 5 未改 V1～V8、未部署、未推送，不替代 Step 6 发布验收。
