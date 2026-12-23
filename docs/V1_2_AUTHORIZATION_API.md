# V1.2 用户数据源授权接口契约

状态：**Step 1/2/3/4 已完成并经过 review；Step 5 已实现并等待 review（本文件仍是全部 V1.2 的契约基线）**。Step 2 实现数据源能力/ADMIN 授权/V7；Step 3 实现 V8、USER 自助接口、Token 归属与关联失效；Step 4 实现统一运行时授权、排队后重查、`/api/v1/table-info`、受控 DDL/样本/预算/日志、旧 `/api/insert` 的 INSERT 上限和真实 MySQL 验证；Step 5 实现 ADMIN 用户授权/能力/归属筛选页面、USER 我的数据源/我的 Token、角色路由、关联失效确认和完整中英手册。Step 5 新增授权响应 `userTokensRevoked`（列表/详情/创建为 0，编辑/撤销为服务端本次撤销数量）；未部署、未推送。

基线：Step 4 修复基线 `faecb0f`（迁移 V1～V8）；路径、字段和错误码以本文件为准；设计文档第 13 节列出已确认项与冻结项。

## 1. 通用约定

### 1.1 认证和角色

| 命名空间 | 认证 | 角色 | 说明 |
|---|---|---|---|
| `/api/admin/**` | ADMIN 的 Bearer access JWT | ADMIN | 必须 `mustChangePassword=false`；USER 返回 403 `FORBIDDEN` |
| `/api/me/**` | USER 的 Bearer access JWT | USER（设计默认） | 必须 `mustChangePassword=false`；ADMIN 返回 403 `FORBIDDEN` |
| `/api/auth/login`、`/refresh`、`/logout`、`/register`、`/public-config` | 公开/refresh cookie | — | 保持 V1.1 行为 |
| `/api/auth/me`、`/api/auth/change-password` | 任意已登录用户 | ADMIN/USER | 保持 V1.1 行为 |
| `/api/v1/data` | 机器 Token（`Authorization: Bearer igt_...`） | — | 不接受管理 JWT；继续执行数据面 CRUD 权限检查 |
| `/api/v1/table-info` | 机器 Token（`Authorization: Bearer igt_...`） | — | 不接受管理 JWT/旧 API Key；独立的 `allowTableInfo`；可返回结构/DDL/最多 10 行样本/最终有效权限 |
| `/api/insert` | 旧 API Key（`X-API-Key`） | — | 旧数值错误合同；仅 INSERT；不获得 table-info |

- `userId`/`ownerUserId` 等身份字段只能从服务端会话或已有 Token 归属取得；请求体里出现归属字段按非法请求处理。
- `X-User-Id`、query 中的 `userId` 等请求参数不作为身份来源。
- 认证失败返回 401；角色不允许返回 403；不泄漏其他用户 Token/授权是否存在。

### 1.2 错误响应

沿用 `GlobalExceptionHandler` 的错误结构，空字段省略：

```json
{
  "code": "FORBIDDEN",
  "message": "当前用户没有该数据源的有效授权",
  "traceId": "...",
  "requestId": null,
  "sqlState": null,
  "vendorCode": null,
  "details": null
}
```

- 带字段校验的 JSON 错误使用 400 `VALIDATION_ERROR`。
- 旧 `/api/insert` 继续使用 `{code:<HTTP status>, message:...}` 数值合同，不套用本文件的新错误结构。
- 不新增泛化的 `GRANT_REQUIRED`/`GRANT_TABLE_NOT_ALLOWED` 等重复含义码：用户侧无授权、表/操作/数据源越界统一使用 403 `FORBIDDEN`；授权不存在/其他用户 Token 统一使用 404 `NOT_FOUND`。新增 `GRANT_REVOKED` 仅表示“对已撤销授权做编辑/撤销”。
- 配置校验类请求（ADMIN 创建/编辑授权、管理员 Token、旧 API Key）把操作配置到数据源上限之外，是配置校验失败，使用 400 `VALIDATION_ERROR`；USER 自助 Token 选择范围或数据面执行时超出有效交集，是权限失败，使用 403 `FORBIDDEN`。数据源停用使用 422 `DATASOURCE_DISABLED`。
- 授权/Token/数据源创建或编辑必须至少有一项能力：CRUD 操作集合非空或 `allowTableInfo=true`；集合可以为空但不能两者都为空。table-info 不是 CRUD 操作集合的成员，不从 SELECT 推导。
- 历史数据源、历史授权、历史 Token 的 `allowTableInfo` 默认为 false；历史 Token 不自动获得 table-info。新增接口/字段只追加，不改变旧 Token 的行为。

### 1.3 回填、时间、ID

- 请求中的 `dataSourceId`/`version` 使用 JSON number；响应中的 `id`、`dataSourceId`、`userId`、`ownerUserId`、`grantId` 使用字符串（沿用当前 Token/DataSource 响应风格）。
- 时间为 ISO-8601；未设置/无过期时间为 `null`。
- 表身份沿用 `TableIdentity`：`{catalog, schema, table}`，空值归一为 `null`，精确匹配，不解释为通配符。
- 操作沿用 `DataOperation`：`INSERT`、`SELECT`、`UPDATE`、`DELETE`。
- 新接口的响应增加字段；不删除、不改名 V1.1 已返回字段。

### 1.4 分页/排序

沿用 `PageParams`/`PageResponse`：

- `page` 默认 1；`pageSize` 默认 20，最大 100。
- 默认排序 `id desc`；排序键和方向必须白名单；非法值 400 `VALIDATION_ERROR`。
- 授权列表的 `status` 默认 `active`；Token/授权查询的 `status` 只接受 `active`、`revoked`、`all`。
- 不分页的接口在下面单独注明。

### 1.5 版本与审计

- 授权编辑/撤销必须带 `version`；不一致返回 409 `VERSION_CONFLICT`。
- `POST` 创建成功返回 200（沿用现有创建接口风格），响应包含授权和版本。
- 成功审计与业务写入同一事务；失败审计独立；操作者、来源 IP、traceId 使用现有审计字段。
- 审计摘要不包含密码、JDBC URL、Token hash、Token 明文或数据库用户名。

## 2. 数据源接口调整

### 2.1 允许操作上限

`POST /api/admin/datasources`、`PUT /api/admin/datasources/{id}` 请求增加：

```json
{
  "allowedOperations": ["INSERT", "SELECT", "UPDATE", "DELETE"],
  "allowTableInfo": true
}
```

- 创建未提供 `allowedOperations` 时默认四项，`allowTableInfo` 默认 false；元素未知/重复返回 400 `VALIDATION_ERROR`。
- `allowedOperations` 显式空数组只有在 `allowTableInfo=true` 时合法；两者都不提供/同时为空时返回 400。**至少一项能力**。
- 更新未提供 `allowedOperations` 时保留现有 CRUD 集合，未提供 `allowTableInfo` 时保留现有值；更新可以通过显式 `allowTableInfo=false`/空 CRUD 收缩，但不能同时没有能力。显式 JSON null 按“未提供”处理，不表示清空/关闭；清空必须显式空数组，关闭必须显式 false。
- 当前 `version` 乐观锁继续适用；更新时版本不匹配 409 `VERSION_CONFLICT`。
- 数据源 `GET`、`/page` 响应增加 `"allowedOperations": [...]`、`"allowTableInfo": true|false`。
- table-info 不属于 CRUD 操作集合，不从 SELECT/INSERT 推导；数据源关闭 `allowTableInfo` 后，所有机器 Token 的 table-info 立即不可用。
- 该上限约束该数据源的管理员 Token、用户 Token、旧 API Key 和旧 `/api/insert`。
- 数据源上限收缩不自动改写用户授权/Token 配置；运行时取交集。数据源上限扩大不自动增加 Token 操作。
- 数据源存在任意授权历史（包括已撤销）时不能物理删除，删除返回 409 `DATASOURCE_IN_USE`，`details.dataSourceGrants` 给出授权引用数。历史保留，不因数据源编辑自动删除。
- **Step 2 仅完成能力配置/保存和授权后端。数据源 CRUD/`allowTableInfo` 尚未在 `/api/v1/data`、table-info 或旧 `/api/insert` 执行入口强制；运行时接入属于第 4 步。因此 Step 2 不能单独发布到服务器，也不能宣称旧 Token 已受新增上限控制。**

### 2.2 现有元数据接口不变

- `GET /api/admin/datasources/{id}/tables`、`GET /api/admin/datasources/{id}/columns` 仍只给 ADMIN，继续返回完整可见元数据。
- USER 不调用这两个接口；使用第 4 节的 `/api/me` 接口。

## 3. ADMIN 用户授权接口

所有接口需要 ADMIN 会话。授权对象是 `USER` 账户；新建授权时目标必须是 `USER` 角色。已存在授权的用户后来提升为 ADMIN 时保留历史/当前记录，ADMIN 可读取、编辑或撤销，但 USER 自助接口不再对该账号开放（默认，见第 13 节）。

### 3.1 列表

```http
GET /api/admin/users/{userId}/data-source-grants
```

查询参数：

| 参数 | 默认 | 说明 |
|---|---|---|
| `status` | `active` | `active` / `revoked` / `all`；`all` 返回历史 |
| `page` | 1 | 页码 |
| `pageSize` | 20 | 1–100 |
| `sort` | `id` | `id` / `createdAt` / `updatedAt` |
| `direction` | `desc` | `asc` / `desc` |

响应：

```json
{
  "items": [
    {
      "id": "17",
      "userId": "3",
      "username": "alice",
      "dataSourceId": "1",
      "dataSourceName": "sys_test",
      "dataSourceEnabled": true,
      "allowedTables": [
        {"catalog": null, "schema": null, "table": "AI_SCORE"}
      ],
      "allowedOperations": ["INSERT"],
      "allowTableInfo": true,
      "effectiveAllowedOperations": ["INSERT"],
      "effectiveAllowTableInfo": true,
      "version": 2,
      "revoked": false,
      "revokedAt": null,
      "createdAt": "2026-12-23T02:00:00Z",
      "updatedAt": "2026-12-23T02:05:00Z",
      "userTokensRevoked": 0
    }
  ],
  "total": 1,
  "page": 1,
  "pageSize": 20,
  "totalPages": 1
}
```

- 用户不存在：404 `NOT_FOUND`。
- 只有**授权未撤销、是当前授权、目标用户启用、数据源启用**时，`effectiveAllowedOperations` = 已保存授权 CRUD 操作 ∩ 数据源当前 CRUD 上限，`effectiveAllowTableInfo` = 授权 `allowTableInfo` ∩ 数据源 `allowTableInfo`。以上任一条件不满足时，两者分别返回 `[]` 和 `false`；不静默改写已保存的 `allowedOperations`/`allowTableInfo`。数据源停用时 `dataSourceEnabled=false`；不改变授权行。响应字段仅供展示，元数据查询/数据执行仍须各自完整鉴权，不能以 `effective*` 作为安全依据。
- 历史授权（`status=all/revoked`）同样返回 `revoked` 和 `revokedAt`；历史行不提供恢复。已撤销或不是当前指针的授权，`effectiveAllowedOperations=[]`、`effectiveAllowTableInfo=false`，但保存的 `allowedOperations`/`allowTableInfo` 和表集合仍原样返回（Step 2 已实现）。
- Step 5 补充响应字段 `userTokensRevoked`：列出/详情/创建响应为 0；编辑和撤销响应为同一事务内实际撤销的 USER Token 数量，页面直接展示该服务端值，不自行推断。旧 Token 不因后续重新授权恢复。

### 3.2 创建

```http
POST /api/admin/users/{userId}/data-source-grants
```

请求：

```json
{
  "dataSourceId": 1,
  "allowedTables": [
    {"catalog": null, "schema": null, "table": "AI_SCORE"}
  ],
  "allowedOperations": ["INSERT"],
  "allowTableInfo": true
}
```

规则：

- 目标用户必须存在且为 `USER`；目标用户可以被停用（预授权），但停用用户的 Token 创建/轮换必须失败。数据源必须存在且启用；表必须经真实元数据解析、规范化，不能是通配符/省略 schema 的猜测。
- `allowedOperations` 可为空，但必须至少有一项能力：CRUD 集合非空或 `allowTableInfo=true`。CRUD 操作必须是数据源当前 CRUD 上限的子集；`allowTableInfo` 必须不超出数据源允许。
- 只有 table-info、没有 CRUD 操作的授权允许创建。
- 同一用户/同一数据源已有当前授权：409 `ALREADY_EXISTS`，不覆盖。
- 用户/数据源不存在：404 `NOT_FOUND`；数据源停用：422 `DATASOURCE_DISABLED`；表不存在/歧义/解析失败：400 `VALIDATION_ERROR`/`METADATA_READ_FAILED`；CRUD 操作或 table-info 超出数据源上限：400 `VALIDATION_ERROR`；目标不是 USER：400 `VALIDATION_ERROR`（已确认）。
- 目标用户可以被停用（预授权）；请求中不得设置 `id`、`version`、`revokedAt`、`createdBy` 等字段，这些字段和未知字段由 `@JsonIgnoreProperties(ignoreUnknown=false)` 拒绝。用户来自路径，创建来自会话。
- 成功写入历史授权、当前授权指针和审计，同一事务。
- 响应：第 3.1 的单个 `GrantResponse`。

审计：`DATA_SOURCE_GRANT_CREATE`, objectType=`data_source_grant`, objectId=新授权 id；摘要含 userId、dataSourceId、版本、CRUD 操作集合、`allowTableInfo` 和表数量。

### 3.3 详情

```http
GET /api/admin/data-source-grants/{grantId}
```

返回单个 `GrantResponse`。不存在/非当前均按授权 id 查历史；不存在 404 `NOT_FOUND`。

### 3.4 编辑

```http
PUT /api/admin/data-source-grants/{grantId}
```

请求：

```json
{
  "allowedTables": [
    {"catalog": null, "schema": null, "table": "AI_SCORE"}
  ],
  "allowedOperations": ["INSERT", "SELECT"],
  "allowTableInfo": true,
  "version": 2
}
```

规则：

- 用户、数据源不可修改；请求中的 `userId`/`dataSourceId` 不允许改变绑定，出现则按未知字段 400 拒绝。
- 只能编辑当前有效授权；已撤销返回 409 `GRANT_REVOKED`。
- `version` 必须匹配，否则 409 `VERSION_CONFLICT`。
- 编辑是补丁语义：`allowedTables` 必填且非空；`allowedOperations` 省略或 JSON null 时保留现有 CRUD 集合，显式 `[]` 才清空；`allowTableInfo` 省略或 JSON null 时保留现有值，显式 false 才关闭。合并后的最终配置再检查“至少一项能力”和数据源上限，不能把省略后的空值当成清空。
- 事务内按当前授权行合并/重查版本；过期快照/过期原值不能覆盖新版本。失败时授权版本和成功审计都不改变。
- 表/CRUD 操作/table-info 校验同创建（数据源必须启用、表真实、操作/能力属于数据源上限）。
- Step 2 在同一事务内递增授权版本并写成功审计；**Token 关联/失效及受影响 Token 数量不在 Step 2 实现范围内**（V8 尚未创建），不能把“编辑已让所有用户 Token 失效”标为本步验收。该语义仍为后续步骤目标，不能单独发布 Step 2 到服务器。
- 响应为更新后的 `GrantResponse`，`version` 递增。
- 失败时授权和成功审计全部回滚；独立失败审计照常记录。

审计：`DATA_SOURCE_GRANT_UPDATE`, 摘要包含版本、CRUD 操作集合、`allowTableInfo` 和表数量；Step 2 不写 Token 数量。

### 3.5 撤销

```http
POST /api/admin/data-source-grants/{grantId}/revoke
```

请求：

```json
{ "version": 2 }
```

规则：

- 只能撤销当前有效授权；已撤销返回 409 `GRANT_REVOKED`；版本不匹配 409 `VERSION_CONFLICT`。
- 同一事务：删除当前授权指针、写历史 `revoked_at`、递增版本、写审计。关联用户 Token 的失效属于后续步骤（V8/Step 3），Step 2 不实现。
- 撤销后无恢复接口；重新授权只能走第 3.2 节新建，产生新 id。
- 响应返回更新后的 `GrantResponse`（`revoked=true`，含递增后的 `version`），与编辑响应保持同一资源形态。

审计：`DATA_SOURCE_GRANT_REVOKE`, 摘要包含 userId、dataSourceId、版本、能力和表数量；Step 2 不写 Token 数量。

### 3.6 ADMIN 对用户 Token 的管理

接口沿用 V1.1 的 `/api/admin/tokens/**`。该组接口的原有 ADMIN 权限、列表/分页、创建/编辑/轮换/撤销/软删除契约保留，并做以下扩展：

- 列表/详情/分页响应增加：`ownerType`、`ownerUserId`、`ownerUsername`、`grantId`、`grantVersion`、`allowTableInfo`、`effectiveAllowTableInfo`、`effectiveAllowedTables`、`effectiveAllowedOperations`。
- `/api/admin/tokens/page` 增加查询参数：`ownerType=ADMIN|USER`、`ownerUserId`。
- 列表/详情仍返回 `owner` 字段；不返回 Owner 的密码或 JDBC 配置。
- `POST /api/admin/tokens` 只能创建 `ownerType=ADMIN`；请求中的归属类型/归属用户/授权字段按未知字段返回 400。管理员 Token 的 CRUD 操作/table-info 超出数据源当前上限时返回 400 `VALIDATION_ERROR`；至少一项能力；`allowTableInfo` 默认 false。
- `PUT /api/admin/tokens/{id}`：
  - ADMIN Token 保持 V1.1 配置编辑能力（可改数据源/表/操作等），但 CRUD 操作/table-info 必须属于数据源当前上限，且至少一项能力；`allowTableInfo` 省略/null 仍按 V1.1 的 false 处理（ADMIN Token 不是补丁语义）。
  - USER Token 只能修改名称、允许表、允许 CRUD 操作、`allowTableInfo`、启用状态、过期时间；`dataSourceId`、`ownerType`、`ownerUserId`、`grantId`、`grantVersion`、输入插件不可改。USER Token 的名称/表/操作/`allowTableInfo`/`enabled` 省略或 null 保留，`expiresAt` 省略或 null 清除（与 4.7 使用同一补丁语义）；`dataSourceId`/`inputPluginCode` 可省略、null 或传当前值，传其他值 403 `FORBIDDEN`。超出当前授权/数据源上限返回 403 `FORBIDDEN`。
- `POST /api/admin/tokens/{id}/rotate`：
  - ADMIN Token：保持 V1.1 轮换。
  - USER Token：按归属用户/授权重新校验；新 Token 继承用户、授权、输入插件（`json`）、CRUD 操作和 `allowTableInfo` 当前有效配置；旧 Token 撤销。不能用管理端把用户 Token 变成 ADMIN Token。
- `DELETE /api/admin/tokens/{id}` 仍是撤销；`POST /api/admin/tokens/{id}/delete`、`/api/admin/tokens/delete` 仍是软删除；对用户 Token 的归属/授权历史不删除。
- 管理端不能创建归属他人的用户 Token；不能修改归属；不能把 ADMIN Token 转成 USER Token。

审计：ADMIN 对用户 Token 的编辑/轮换/撤销/删除继续写 `TOKEN_*`，摘要增加 owner/grant；审计 actor 是 ADMIN。

## 4. USER 自助接口

`/api/me/**` 需要 USER 会话且 `mustChangePassword=false`（设计默认；与当前 `/api/admin/**` 的行为对齐）。ADMIN 调用返回 403 `FORBIDDEN`，使用 `/api/admin/**`。

### 4.1 我的数据源

```http
GET /api/me/data-sources
```

返回当前有效授权的列表；不分页（仅当前授权，按数据源名称/ID 稳定排序；后续如需要再增加 page，不变更字段）：

```json
{
  "items": [
    {
      "dataSourceId": "1",
      "dataSourceName": "sys_test",
      "dataSourceEnabled": true,
      "grantId": "17",
      "grantVersion": 2,
      "allowedTables": [
        {"catalog": null, "schema": null, "table": "AI_SCORE"}
      ],
      "allowedOperations": ["INSERT", "SELECT"],
      "allowTableInfo": true,
      "effectiveAllowedOperations": ["INSERT", "SELECT"],
      "effectiveAllowTableInfo": true
    }
  ]
}
```

- 不返回 `jdbcUrl`、`username`、密码、驱动、连接池、文件路径、内部 SQL 或其他连接信息。
- 无授权返回空 `items`，不返回 403；创建 Token 时才会因无授权失败。
- 已撤销授权不出现在 USER 列表；历史只在 ADMIN 授权页查看。
- 仅返回用户启用、授权未撤销、当前指针且数据源启用的有效授权；数据源停用时该授权不出现在 USER 列表（`dataSourceEnabled` 因此恒为 true），启用后恢复显示。数据源停用不撤销已有用户 Token；不能创建/编辑/轮换 Token。
- 用户停用由 `/api/me/**` 的会话拦截器返回 401，不返回任何数据源条目。

### 4.2 授权表

```http
GET /api/me/data-sources/{dataSourceId}/tables
```

- 只返回当前用户在该数据源当前有效授权中允许的表；必须使用真实 JDBC 元数据解析后的规范身份。
- 响应沿用 `TableListResponse` 结构：`{ "tables": [{catalog,schema,table,type}], "truncated": false }`；只包含授权集合，不能返回库中其他表。
- 当前授权不存在/不是当前用户：404 `NOT_FOUND` 或 403 `FORBIDDEN`（默认按无授权 403；不泄漏其他用户授权）；数据源停用：422 `DATASOURCE_DISABLED`。
- 不得复用 ADMIN 的表列 controller 直接返回整库。

### 4.3 授权列

```http
GET /api/me/data-sources/{dataSourceId}/columns?catalog=&schema=&table=
```

- `table` 必填；请求表必须解析到当前授权表中的真实物理对象。
- 响应沿用 `ColumnListResponse`；只返回该授权表的列；不能通过 query 换表、换 schema 或大小写绕过。
- 无授权/表不在授权：403 `FORBIDDEN`（不返回其他表列）；数据源停用 422。
- **授权列必须同时具备当前有效授权的 `allowTableInfo=true` 和数据源当前 `allowTableInfo=true`；table-info 是独立能力，不从 SELECT 推导。仅 INSERT 或没有任何 table-info 的授权调用本接口返回 403 `FORBIDDEN`。**（本句为 Step 3 补齐，Step 1 原文未明确。）
- 响应不含连接信息、JDBC 类型之外的管理配置。

### 4.4 我的 Token 列表

```http
GET /api/me/tokens/page
```

查询参数：`page`、`pageSize`、`sort`（`id|name|createdAt|updatedAt`）、`direction`、`status`（默认 `active`；`revoked`/`all`）、`name`（包含匹配）、`dataSourceId`。

- 只查询 `owner_user_id=当前会话用户 id` 且未归档的 Token；不接受 `ownerUserId`/`ownerType` 参数。
- 响应为 `PageResponse<ApiTokenResponse>`，增加归属/授权/有效范围字段。
- 默认有效与 V1.1 页面一致；`revoked` 只显示已撤销；`all` 包含未归档的已撤销/过期/停用 Token。
- 其他用户 id 不出现；不能通过改 `status`/分页读其他用户。

### 4.5 我的 Token 详情

```http
GET /api/me/tokens/{id}
```

- 仅返回自己未归档的 Token；他人/不存在/已归档均 404 `NOT_FOUND`。
- 返回与列表相同的 `ApiTokenResponse`，不返回 hash/明文。

### 4.6 创建我的 Token

```http
POST /api/me/tokens
```

请求：

```json
{
  "name": "report-writer",
  "dataSourceId": 1,
  "allowedTables": [
    {"catalog": null, "schema": null, "table": "AI_SCORE"}
  ],
  "allowedOperations": ["INSERT", "SELECT"],
  "allowTableInfo": true,
  "enabled": true,
  "expiresAt": "2027-01-01T00:00:00Z"
}
```

- `inputPluginCode` 在 USER 侧不是请求字段：服务端始终保存 `json`，请求中出现该字段按未知字段返回 400 `VALIDATION_ERROR`（Step 3 收紧；不要求客户端传 `json`，也不能传非 `json`）。
- `allowedOperations` 可为空，但必须至少有一项能力：CRUD 操作集合非空或 `allowTableInfo=true`；只有 table-info 的 Token 可以创建。table-info 不从 SELECT 推导。
- 归属用户从会话取得；请求中的 `ownerType`/`ownerUserId`/`grantId`/`grantVersion` 一律拒绝为 400 `VALIDATION_ERROR`（如字段通过未知字段校验）。
- 数据源必须属于当前用户当前有效授权；表必须在授权表内；CRUD 操作和 `allowTableInfo` 必须在授权操作/能力和数据源上限内；无授权返回 403 `FORBIDDEN`；授权撤销/不存在返回 403；表/操作/tableInfo 越界返回 403。
- 数据源停用 422 `DATASOURCE_DISABLED`；用户停用会话已在拦截器返回 401。
- 成功返回 `ApiTokenSecretResponse`（`token` + `tokenInfo`）；明文仅此一次；保存归属/授权/授权版本并写审计。
- 响应字段与第 4.4 节 TokenResponse 一致，包含 `ownerType=USER`、`ownerUserId`、`grantId`、`grantVersion`。

### 4.7 编辑我的 Token

```http
PUT /api/me/tokens/{id}
```

请求只允许：

```json
{
  "name": "report-writer",
  "allowedTables": [
    {"catalog": null, "schema": null, "table": "AI_SCORE"}
  ],
  "allowedOperations": ["INSERT"],
  "allowTableInfo": true,
  "enabled": true,
  "expiresAt": null
}
```

- 不能改 `dataSourceId`、`ownerType`、`ownerUserId`、`grantId`、`grantVersion`、`inputPluginCode`；请求出现这些字段返回 400（最终实现拒绝，不能静默修改或忽略）。
- 字段补丁语义（Step 3 明确）：
  - `name`：省略或 `null` 保留原值；非空字符串更新。
  - `allowedTables`：省略或 `null` 保留原表集合；显式 `[]` 返回 400（Token 至少需要一张表）。
  - `allowedOperations`：省略或 `null` 保留原 CRUD 集合；显式 `[]` 清空；清空后若 `allowTableInfo` 仍为 false，最终返回 400。数组中的 `null` 非法。
  - `allowTableInfo`：省略或 `null` 保留原值；显式 `false` 关闭；显式 `true` 需要授权和数据源当前都允许。
  - `enabled`：省略或 `null` 保留原值。
  - `expiresAt`：沿用 V1.1 Token 编辑语义，省略或 `null` 清除过期时间（不保留），非空值必须是未来时间。
- CRUD 操作/table-info 必须仍属于当前授权和数据源上限；至少一项能力；历史 Token 不会默认开启 table-info。
- 只能编辑自己未归档的 Token；他人/不存在/已归档 404 `NOT_FOUND`；已撤销 Token 409 `TOKEN_REVOKED`。
- 表/操作必须在当前授权及数据源上限内；授权必须仍是当前有效且版本匹配；失败 403/409，不能部分保存。授权版本变化/当前指针变化返回 409 `TOKEN_CONFIG_CHANGED`。
- 编辑 Token 不改变 Token 的归属或授权；若要换数据源/授权，必须先撤销/删除旧 Token 再创建。
- 成功后同事务写 `TOKEN_UPDATE` 审计；响应不含明文。

### 4.8 轮换我的 Token

```http
POST /api/me/tokens/{id}/rotate
```

- 行为复用 V1.1 `rotate`：新建 Token 行、旧 Token 撤销、返回新明文一次；不改变旧 Token 的 HTTP 幂等语义（当前接口本身无幂等键）。
- 重新检查归属用户启用、当前授权有效/当前指针/版本、授权表/操作和数据源上限；授权已收缩或已失效时拒绝，不能生成超出新授权的 Token。
- 新 Token 继承归属用户、归属类型、授权、数据源、输入插件、表/CRUD 操作/`allowTableInfo`/启用/过期配置；保留现有 `expiresAt`，不自动续期。
- 旧 Token 已撤销/过期/已归档时的错误沿用 `TOKEN_REVOKED`/`TOKEN_EXPIRED`/404；新 Token 创建失败时旧 Token 保持原状态（沿用 V1.1 轮换原子性）。
- 审计 `TOKEN_ROTATE`，actor=USER，摘要带 owner/grant。

### 4.9 撤销我的 Token

```http
POST /api/me/tokens/{id}/revoke
```

- 仅自己未归档；他人/不存在/已归档 404 `NOT_FOUND`；已撤销重复调用保持幂等（或按现有 token revoke 语义返回成功，不产生越权）。
- 只撤销 Token，不撤销用户授权；授权撤销会反向撤销 Token。
- 成功响应保持 V1.1 撤销风格：`{"message":"Token 已撤销"}`；不返回明文。
- 成功写 `TOKEN_REVOKE` 审计。

### 4.10 软删除我的 Token

```http
POST /api/me/tokens/{id}/delete
POST /api/me/tokens/delete
```

- 单个/批量软删除沿用 V1.1：必须先撤销；未撤销 409 `TOKEN_NOT_REVOKED`；批量最多 100 个，按 id 排序加锁，一项失败整批回滚；已归档/消失的 Token 返回 404，`TOKEN_ALREADY_DELETED` 仅用于并发归档的明确冲突。
- 仅自己 Token；批量中出现他人的 id 时，不得删除任何一项，返回 404（避免泄漏存在性）。
- 归档只隐藏，不物理删除；`api_token` 行、归属/授权、调用日志和审计保留；数据源引用计数仍包含归档 Token。
- 写 `TOKEN_DELETE` 审计；成功响应保持 V1.1 风格。

## 5. 数据执行与 table-info

### 5.1 `POST /api/v1/table-info`

用途：使用机器 Token 查看单个表的真实结构、主键、参考 DDL，并可选择最多 10 行样本。它是独立的数据面元数据接口，不是 `/api/v1/data` 的 CRUD 操作。**Step 4 已实现本接口。**

请求：

```http
POST /api/v1/table-info
Authorization: Bearer igt_...
Content-Type: application/json
```

```json
{
  "requestId": "req-optional-1",
  "catalog": null,
  "schema": null,
  "table": "AI_SCORE",
  "includeSample": false
}
```

- 只有 `table`、可选 `catalog`/`schema`、可选 `requestId`、可选 `includeSample`（默认 false）；不接受 `operation`、`columns`、`where`、`rows`、`limit` 或未知字段。`requestId` 最长 128。
- Step 4 明确：`includeSample` 若出现必须是 JSON boolean，显式 `null`、字符串或其他类型均返回 400；省略时为 false。`requestId`/`catalog`/`schema` 可省略或为 null。重复 key、尾随内容、非法 UTF-8 和错误标量类型一律 400。
- 表身份按 `TableIdentity` 精确解析，省略 catalog/schema 由连接默认值解析；不能按字符串、前缀、通配符或大小写绕过。
- 请求使用 `application/json`；不经过输入插件的 CRUD 解析。Token 仍必须有有效插件绑定，但 table-info 不要求任何 CRUD 操作，也不由输入插件支持 SELECT 推导。

成功响应沿用 `ApiDataResponse` 外层（`code`/`message`/`traceId`/`requestId`/`data`）：

```json
{
  "code": "OK",
  "message": "ok",
  "traceId": "trace-id",
  "requestId": "req-optional-1",
  "data": {
    "operation": "TABLE_INFO",
    "table": {
      "catalog": null,
      "schema": "sys_test",
      "table": "AI_SCORE",
      "type": "TABLE"
    },
    "columns": [
      {
        "columnName": "ID",
        "typeName": "BIGINT",
        "sqlType": -5,
        "columnSize": 19,
        "decimalDigits": 0,
        "nullable": false,
        "defaultValue": null,
        "autoIncrement": true,
        "generated": false,
        "ordinalPosition": 1,
        "primaryKey": true
      }
    ],
    "primaryKeys": ["ID"],
    "ddl": "CREATE TABLE `sys_test`.`AI_SCORE` (...)",
    "ddlSource": "DATABASE",
    "ddlExact": true,
    "includeSample": true,
    "sample": {
      "rows": [{"ID": 1}],
      "returnedRows": 1,
      "truncated": false
    },
    "effectivePermissions": {
      "allowedOperations": ["SELECT"],
      "allowTableInfo": true,
      "allowedTables": [
        {"catalog": null, "schema": "sys_test", "table": "AI_SCORE"}
      ]
    }
  }
}
```

字段规则：

- `columns` 是结构化列信息：沿用现有列元数据并增加 `primaryKey` 布尔标记；`primaryKeys` 按 JDBC KEY_SEQ 升序列出主键列名数组；元数据参考 DDL 使用同一顺序，不按表列顺序或列名字母排序；`table` 是经真实元数据解析后的物理对象。
- `ddl` 是**参考 DDL**，只读展示，不能执行，也不保证可直接用于迁移；`ddlSource` 值恒定冻结为：
  - `DATABASE`：从目标方言读取到原生 DDL；`ddlExact=true`；
  - `JDBC_METADATA`：由 JDBC 元数据生成参考 DDL；`ddlExact=false`；
  - `NONE`：无法生成；`ddl=null`，`ddlExact=false`。
  - 只有目标方言/驱动明确不支持或没有可用 DDL 结果时才允许降级到 `JDBC_METADATA`/`NONE`。**超时、查询取消、连接中断/断开、权限或目标库执行错误必须按现有超时/取消/连接/目标错误语义传播，不能回退成参考 DDL 或 `NONE` 而掩盖失败。**
  - Step 4 实现：`DATABASE` 仅对 MySQL 兼容方言（`mysql`、`starrocks`）使用 `SHOW CREATE TABLE <已解析的限定表>`；其他方言（含 H2）或 `SQLFeatureNotSupportedException` 使用有界 JDBC 元数据生成；视图在无原生 DDL 时返回 `NONE`。原生查询的超时/取消/连接/权限/目标 SQL 错误按数据面目标错误传播；`SQLFeatureNotSupportedException` 才回退。DDL 读取和生成均受响应字节预算限制。
- `includeSample=true` 时：本次凭据的最终有效集合必须包含 `SELECT`（`effectiveAllowedOperations`），否则**整个请求拒绝** 403 `FORBIDDEN`，不能只返回结构。样本最多 10 行；`sample.truncated=true` 表示表中还有样本之外的行（建议查询 11 行探测，但响应最多 10 行）；样本由服务端使用该表的列集合读取，不允许客户端指定列/where/limit/SQL；沿用现有 SELECT 值转换、有界文本读取、响应大小预算和 statement timeout。`includeSample=false` 时 `sample=null`，不读取目标数据，只读取结构/参考 DDL。
- `effectivePermissions` 必须返回本次凭据的最终有效权限：`allowedOperations` 是数据源/授权/Token/插件交集后的 CRUD 集合；`allowTableInfo` 是最终三段交集；`allowedTables` 是最终有效表集合。只有 table-info 的 Token 返回 `allowedOperations=[]`、`allowTableInfo=true`。
- 表集合必须在授权表和 Token 表都经 `PhysicalTableResolver` 规范化到真实 `PhysicalTableKey(catalog,schema,table)` 后再求交，不能直接比较原始 JSON 或客户端字符串。
- 整个 table-info 响应（列、主键、DDL、样本、最终权限）受统一响应大小预算约束；DDL 也受长度/读取预算限制，超预算按现有有界错误返回，不能截断成看似成功的 DDL。
- 成功响应不返回密码、JDBC URL、连接用户名、驱动/连接池配置或任何不在本次授权范围内的表信息。

权限与错误：

- 认证/归属/授权使用与 `/api/v1/data` 相同的机器 Token 链：Token 有效、用户归属启用、授权当前有效、数据源启用；否则 401/403/409/422/503 按现有语义。
- 最终 `effectiveTableInfo`（数据源 ∩ 授权 ∩ Token）必须为 true；否则 403 `FORBIDDEN`。
- **表不存在或表不在有效授权集合统一返回同一响应**（403 `FORBIDDEN`，同一安全消息），不区分存在性，不能通过 catalog/schema/table 大小写或默认 schema 探测未授权表。
- `includeSample=true` 且最终有效操作中没有 SELECT：403 `FORBIDDEN` 并拒绝整个请求；该检查不依赖目标表是否存在。
- 请求格式/字段非法：400 `VALIDATION_ERROR`；数据源停用/不可用按现有数据面 422/503；排队满/超时 429/504；执行预算/statement timeout 沿用现有数据面错误；worker 排队后发现 Token/数据源/插件配置变化继续使用 `409 TOKEN_CONFIG_CHANGED` / 401。

调度、预算和日志：

- `POST /api/v1/table-info` 与 `/api/v1/data` 共用现有接收准入、请求体预算、`DataExecutionPool` 的全局/单源许可与排队、`DeferredResult`、执行预算、statement timeout、数据源停用队列取消和执行中取消语义；不新增第二个池/队列。
- worker 开始前重查 Token、归属用户、当前授权/版本、数据源和 `allowTableInfo`；目标 JDBC 元数据/DDL/样本在元数据库行锁之外读取。
- `data_call_log` 以 `operation=TABLE_INFO` 记录表、状态、样本返回行数、队列/执行耗时和脱敏错误；**不记录 DDL、列清单、样本值、Token、连接信息**。成功/失败都不写管理审计，数据面日志由现有调用日志查询页面查看。日志筛选的 `operation` 枚举已在 OpenAPI/管理页面日志筛选中加入 `TABLE_INFO`；CRUD 的 `DataOperation` 枚举仍只有四类。
- table-info 不更新 Token `last_used_at`（现有系统也未实现），不写目标库；DDL 不执行，样本只读且受 SELECT 权限约束。

### 5.2 `/api/v1/data`

**Step 4 已实现运行时授权与排队后重查。** 保留 `Authorization: Bearer <machine token>` 和现有请求体，不新增用户身份参数。运行时逐步强制：

1. 机器 Token 必须有效、启用、未撤销、未过期。
2. 用户 Token 的归属用户必须存在且启用；关联授权必须是当前授权，当前指针指向同一授权，Token 的 `grantVersion` 等于当前版本。
3. 有效操作 = `数据源 allowedOperations ∩ 授权 allowedOperations ∩ Token allowedOperations ∩ 插件支持操作`。
4. 有效表 = `授权 allowedTables ∩ Token allowedTables`；两边先经 `PhysicalTableResolver` 规范化到真实 `PhysicalTableKey(catalog,schema,table)` 再求交，不能直接比较原始 JSON/字符串；再解析请求表；请求表必须与解析后的真实对象一致。
5. 数据源必须存在且启用；缺失/停用沿用 `DATASOURCE_UNAVAILABLE`/`DATASOURCE_DISABLED` 语义。
6. 排队任务在 worker 开始前执行以上检查；已开始执行的事务不承诺被撤销操作回滚。

建议/保留的错误映射：

| 情况 | 状态/码 |
|---|---|
| 机器 Token 无效、过期、撤销、用户归属失效、用户停用、授权已撤销/版本失效（防止绕过） | 401 `UNAUTHENTICATED` |
| Token 有效但操作/表/数据源范围不足，或数据源上限移除该操作 | 403 `FORBIDDEN` |
| 数据源停用/不可用 | 503 `DATASOURCE_UNAVAILABLE`（或现有数据源停用码按当前路径语义） |
| 排队后 Token 的数据源/插件被改 | 409 `TOKEN_CONFIG_CHANGED` |
| 排队后授权/用户状态变化 | 401 `UNAUTHENTICATED` 或 403 `FORBIDDEN` 按现有 worker 路径选择；不得执行写入 |

### 5.3 旧 `/api/insert`

**Step 4 已实现数据源 INSERT 上限的配置和 worker 校验。** 保留 `X-API-Key`、`{code,message}` 数值合同、`code=0` 成功和 400 约束错误映射。新增数据源 `allowedOperations` 的 INSERT 检查：

- 旧 API Key 的 `ApiKeyService.create/update` 在数据源不允许 INSERT 时不得新建/继续启用该 Key；管理端是配置校验，返回 400 `VALIDATION_ERROR`（字符串错误结构）。
- 旧 `/api/insert` 在 worker 执行前重查数据源启用和 INSERT 上限；数据源移除 INSERT 后返回旧数值合同中的 403 非 0 错误，不写入目标库。
- 旧 API Key 无用户归属、授权版本、用户停用语义；不得把它们伪装成用户 Token；旧 API Key 不获得 table-info 能力。

## 6. 审计动作清单

| 动作 | 操作者 | 对象 | 摘要/边界 |
|---|---|---|---|
| `DATA_SOURCE_GRANT_CREATE` | ADMIN | data_source_grant | userId、dataSourceId、版本、CRUD 操作集合、`allowTableInfo` |
| `DATA_SOURCE_GRANT_UPDATE` | ADMIN | data_source_grant | 版本、影响 Token 数量、能力变更；不写表/凭据敏感内容 |
| `DATA_SOURCE_GRANT_REVOKE` | ADMIN | data_source_grant | 版本、影响 Token 数量 |
| `TOKEN_CREATE` / `TOKEN_UPDATE` / `TOKEN_ROTATE` / `TOKEN_REVOKE` / `TOKEN_DELETE` | ADMIN 或 USER（已确认：USER 也写同一表） | api_token | 归属用户/授权、CRUD 操作/`allowTableInfo` 和前缀；绝不写明文/hash |
| `USER_UPDATE` | ADMIN | user | 停用/启用时增加失效用户 Token 数量（保持既有字段） |
| `DATASOURCE_UPDATE` | ADMIN | data_source | CRUD 操作上限/`allowTableInfo` 变更；不冒充授权变更 |

table-info 调用不写管理审计，按第 5.1 节写 `data_call_log`（`operation=TABLE_INFO`）；该日志不保存 DDL/列清单/样本值。USER 自助 Token 操作沿用现有成功/失败审计与脱敏规则，审计 actor 记录真实 USER。

## 7. 并发/事务/锁边界（接口层提示）

- 授权创建依赖当前授权指针的主键唯一性，不使用“先查后插”；`data_source_grant_current` 增加 `(grant_id,user_id,data_source_id)` 复合外键保证用户/数据源/授权一致。
- 授权编辑/撤销的 `version` 检查与写入、关联 Token 失效、成功审计同事务；版本冲突 409 `VERSION_CONFLICT`。
- 统一锁顺序：`data_source（如依赖）→ sys_user（如涉及）→ data_source_grant_current → data_source_grant → api_token（id 升序）`；授权编辑/撤销必须先锁用户再锁授权，不能写成“授权 → Token”。目标 JDBC 元数据校验在锁外，提交前按设计文档第 9 节重查版本/状态。
- 用户 Token 创建/更新/轮换与管理端用户 Token 管理遵循同一顺序；ADMIN Token 仅 `DS → Token`；Token 单独撤销/删除只锁 Token。
- Token 创建/轮换与授权编辑/撤销、用户停用、数据源上限/table-info 改变的并发结果见设计文档第 9 节及 API 第 5.1 节；不能产生绕过新授权的有效凭据。
- 数据面/table-info 排队重查继续沿用现有 worker 路径；不新增强制回滚、JVM 表锁或自动重试；目标元数据/DDL/样本不在元数据库行锁内读取。

## 8. 兼容性

- 保留现有 `GET /api/admin/tokens`、`/page`、`POST`、`PUT`、`DELETE`、`/rotate`、`/delete` 路径和 V1.1 字段。
- 保留现有 `DELETE /api/admin/tokens/{id}` 表示撤销；软删除仍是 `/delete`，不是物理删除。
- 保留 `api_token_archive` 与历史调用日志；归档 Token 的归属（历史 ADMIN）和引用不被删除。
- 旧 `/api/admin/api-keys` 和 `/api/insert` 继续工作；旧接口的字符串/数值错误差异不因 V1.2 改变（当前 `api_key` 管理端走字符串错误，`/api/insert` 走数值错误）。
- 数据源已有默认全部 CRUD、`allowTableInfo=false`；升级后现有管理员 Token、用户（如果有历史数据）和旧 API Key 不因新字段突然中断。
- 历史 Token 不自动获得 table-info；历史数据源/历史授权默认 false；需要时由 ADMIN 显式开启数据源/授权/Token 三层。
- 新增 `POST /api/v1/table-info` 是唯一新增的数据面 HTTP 入口；`/api/v1/data` 的旧请求/响应和旧 API Key 保持不变。
- `lastUsedAt`、数据调用日志的 owner/catalog/schema 不作为本版承诺。

## 9. 页面交互对应

- 数据源配置表单增加“允许操作”和“允许查看表结构”；保存后管理端列表/编辑显示上限；两者不能同时为空。
- 用户与授权 → 数据源授权：选择 USER，展示当前/历史授权；新增/编辑/撤销；编辑前提示 Token 失效；表来自真实元数据，操作/table-info 只能选数据源上限；允许只有 table-info。
- 管理端 Token 页增加归属用户/类型、table-info 能力和有效范围展示/筛选；用户 Token 的数据源/归属只读；管理端 Token 创建只创建 ADMIN。
- USER “我的数据源”只显示 `/api/me/data-sources` 的安全投影（含 table-info）；“我的 Token”使用 `/api/me/tokens/**`，创建/编辑只能选授权范围，输入插件固定 `json`，允许只有 table-info，默认有效/已撤销/全部、单个/批量软删除保持 V1.1。
- 本版不新增 table-info 浏览器页面；table-info 走机器 Token 接口。
- 前端隐藏按钮不替代后端校验；所有上述限制必须同时在后端执行。

## 10. 未在本版接口中引入的内容

- 不新增应用/组织/租户、成员、自定义角色、字段级/行级权限、审批流、权限 DSL。
- 不新增浏览器可调用的“切换归属用户”或“代创建用户 Token”接口。
- 不新增 Token 物理删除接口；不新增 USER 授权历史恢复接口。
- 不新增 `/api/me` 输入插件列表或用户自定义插件接口。
- 不修改旧 `/api/insert` 的数值响应结构；不将旧 API Key 升级成用户 Token；旧 API Key 不获得 table-info。
- 不新增除 `POST /api/v1/table-info` 之外的数据面 HTTP 入口；`/api/v1/data` 不改造为混合元数据接口，权限检查在现有入口内增加。
- table-info 不提供任意列/where/limit/SQL、不执行 DDL、不返回超过 10 行样本、不新增独立池；DDL 仅参考。

## 11. 复验入口

- OpenAPI 与 operationId 在 Step 5 已同步到 `1.2.0-step5`，56 paths / 73 唯一 operationId；本文件是契约来源之一。
- 第 2/3/4/5 步分别以 H2 合同测试 + 真实 MySQL 专项 IT + 隔离实例浏览器验收验证本文件中的字段、错误、版本、事务、并发和角色边界；第 6 步做完整验收。
- Step 5 的页面、浏览器、手册和未实现项见 [V1_2_STEP5_ACCEPTANCE.md](V1_2_STEP5_ACCEPTANCE.md)；接口和实现若在后续 review 调整，必须同步更新本文件和设计/验收计划。

## 12. 已确认的接口选择（review 答复）

见设计文档第 13 节；以下 8 项已确认，不再作为待确认项：

1. `/api/me/**` 仅 USER；ADMIN 走 `/api/admin/**`。
2. 新建授权目标为 USER；提升为 ADMIN 的账号保留历史/当前授权和已有 Token，但不再新增自助 Token。
3. ADMIN 不能创建归属他人的 Token；可编辑/轮换/撤销/软删除用户 Token，不能改归属/授权/数据源。
4. USER 自助 Token 操作写入同一审计表（actor=USER）。
5. USER Token 输入插件固定 `json`。
6. 数据源停用后重新启用不自动撤销已有用户 Token，重新启用后按当前授权重新可用。
7. 管理员停用/降级不自动撤销其创建的 ADMIN Token；仅显式撤销。
8. USER 页面不展示已撤销授权历史（ADMIN 授权页展示）。

本次 review 修复新增冻结：

- 数据源/授权/Token 的独立 `allowTableInfo`；历史 Token 不自动获得；允许只有 table-info；至少一项能力；`includeSample` 需要 SELECT/最多 10 行/无 SELECT 整请求拒绝；统一不存在/无权；最终有效权限；结构化列/主键/参考 DDL/`ddlSource`/`ddlExact`；复用有界调度、预算、排队重查和脱敏日志。
- 当前授权指针增加 `(grant_id,user_id,data_source_id)` 复合外键；保留主键和 `grant_id` 唯一。
- 元数据校验锁外执行；统一锁顺序和提交前版本/状态重查；数据源/用户/授权/Token 改变的结果已在设计第 9 节和本文件第 7 节定义。
- 新增唯一数据面入口 `POST /api/v1/table-info`；不再声称不新增数据面 HTTP 入口。

### Step3 review: concurrent Token configuration changes

Two boxed Long values must be compared by value, including owner IDs and grant IDs above127. For USER-token edits/rotations on either USER or ADMIN routes, the locked Token must match the configuration snapshot used for validation. A concurrent change to name/table set/operation set/enabled/expiry/table-info returns409 TOKEN_CONFIG_CHANGED. No new secret is issued and the concurrent winner is preserved. Rotation checks current expiry under lock; unchanged disabled tokens may rotate but the replacement stays disabled. This is configuration-conflict detection, not a new public token-version API.
