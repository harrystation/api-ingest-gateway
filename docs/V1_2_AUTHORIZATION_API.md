# V1.2 用户数据源授权接口契约

状态：**Step 1 冻结稿（设计评审中，尚未实现）**。本文件定义 V1.2 新增/调整接口；没有生成 OpenAPI 代码或实现。

基线：`7538e7f`（v1.1.0）。路径、字段和错误码以本文件为准；第 13 节列出需要 review 确认的设计选择。

## 1. 通用约定

### 1.1 认证和角色

| 命名空间 | 认证 | 角色 | 说明 |
|---|---|---|---|
| `/api/admin/**` | ADMIN 的 Bearer access JWT | ADMIN | 必须 `mustChangePassword=false`；USER 返回 403 `FORBIDDEN` |
| `/api/me/**` | USER 的 Bearer access JWT | USER（设计默认） | 必须 `mustChangePassword=false`；ADMIN 返回 403 `FORBIDDEN` |
| `/api/auth/login`、`/refresh`、`/logout`、`/register`、`/public-config` | 公开/refresh cookie | — | 保持 V1.1 行为 |
| `/api/auth/me`、`/api/auth/change-password` | 任意已登录用户 | ADMIN/USER | 保持 V1.1 行为 |
| `/api/v1/data` | 机器 Token（`Authorization: Bearer igt_...`） | — | 不接受管理 JWT；继续执行数据面权限检查 |
| `/api/insert` | 旧 API Key（`X-API-Key`） | — | 旧数值错误合同；仅 INSERT |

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
  "allowedOperations": ["INSERT", "SELECT", "UPDATE", "DELETE"]
}
```

- 创建未提供时默认四项；提供空数组或其元素未知/重复时返回 400 `VALIDATION_ERROR`。
- 更新未提供时保留现有值；更新提供空数组同样拒绝。
- 当前 `version` 乐观锁继续适用；更新时版本不匹配 409 `VERSION_CONFLICT`。
- 数据源 `GET`、`/page` 响应增加 `"allowedOperations": [...]`。
- 该上限约束该数据源的管理员 Token、用户 Token、旧 API Key 和旧 `/api/insert`。
- 数据源上限收缩不自动改写用户授权/Token 配置；运行时取交集。数据源上限扩大不自动增加 Token 操作。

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
      "effectiveAllowedOperations": ["INSERT"],
      "version": 2,
      "revoked": false,
      "revokedAt": null,
      "createdAt": "2026-12-23T02:00:00Z",
      "updatedAt": "2026-12-23T02:05:00Z"
    }
  ],
  "total": 1,
  "page": 1,
  "pageSize": 20,
  "totalPages": 1
}
```

- 用户不存在：404 `NOT_FOUND`。
- `effectiveAllowedOperations` = 已保存授权操作 ∩ 数据源当前操作上限；不静默改写 `allowedOperations`。数据源停用时 `dataSourceEnabled=false`；不改变授权行。
- 历史授权（`status=all/revoked`）同样返回 `revoked` 和 `revokedAt`；历史行不提供恢复。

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
  "allowedOperations": ["INSERT"]
}
```

规则：

- 目标用户必须存在且为 `USER`（当前默认）；目标用户可以被停用（预授权），但停用用户的 Token 创建/轮换必须失败。数据源必须存在且启用；表必须经真实元数据解析、规范化，不能是通配符/省略 schema 的猜测；操作必须非空且是数据源当前上限的子集。
- 同一用户/同一数据源已有当前授权：409 `ALREADY_EXISTS`，不覆盖。
- 用户/数据源不存在：404 `NOT_FOUND`；数据源停用：422 `DATASOURCE_DISABLED`；表不存在/歧义/解析失败：400 `VALIDATION_ERROR`/`METADATA_READ_FAILED`；操作超出上限：400 `VALIDATION_ERROR`；目标不是 USER：400 `VALIDATION_ERROR`（review）。
- 成功写入历史授权、当前授权指针和审计，同一事务。
- 响应：第 3.1 的单个 `GrantResponse`。

审计：`DATA_SOURCE_GRANT_CREATE`, objectType=`data_source_grant`, objectId=新授权 id；摘要含 userId、dataSourceId、版本、操作集合。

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
  "version": 2
}
```

规则：

- 用户、数据源不可修改；请求中的 `userId`/`dataSourceId` 不允许改变绑定。
- 只能编辑当前有效授权；已撤销返回 409 `GRANT_REVOKED`。
- `version` 必须匹配，否则 409 `VERSION_CONFLICT`。
- 表/操作校验同创建（数据源必须启用、表真实、操作属于数据源上限）。
- 同一事务内递增授权版本、失效/撤销该授权关联的全部用户 Token，并写成功审计。旧 Token 即使之后把授权改回原范围也不恢复。
- 响应为更新后的 `GrantResponse`，`version` 递增。
- 失败时授权、Token、成功审计全部回滚；独立失败审计照常记录。

审计：`DATA_SOURCE_GRANT_UPDATE`, 摘要包含影响 Token 数量。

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
- 同一事务：删除当前授权指针、写历史 `revoked_at`、递增版本、撤销关联的全部用户 Token、写审计。
- 撤销后无恢复接口；重新授权只能走第 3.2 节新建，产生新 id。
- 响应返回更新后的 `GrantResponse`（`revoked=true`，含递增后的 `version`），与编辑响应保持同一资源形态。

审计：`DATA_SOURCE_GRANT_REVOKE`, 摘要包含影响 Token 数量。

### 3.6 ADMIN 对用户 Token 的管理

接口沿用 V1.1 的 `/api/admin/tokens/**`。该组接口的原有 ADMIN 权限、列表/分页、创建/编辑/轮换/撤销/软删除契约保留，并做以下扩展：

- 列表/详情/分页响应增加：`ownerType`、`ownerUserId`、`ownerUsername`、`grantId`、`grantVersion`、`effectiveAllowedTables`、`effectiveAllowedOperations`。
- `/api/admin/tokens/page` 增加查询参数：`ownerType=ADMIN|USER`、`ownerUserId`。
- 列表/详情仍返回 `owner` 字段；不返回 Owner 的密码或 JDBC 配置。
- `POST /api/admin/tokens` 只能创建 `ownerType=ADMIN`；不接受、也不解析请求中的归属类型/归属用户/授权字段。管理员 Token 的操作配置超出数据源当前上限时返回 400 `VALIDATION_ERROR`。
- `PUT /api/admin/tokens/{id}`：
  - ADMIN Token 保持 V1.1 配置编辑能力（可改数据源/表/操作等），但操作必须属于数据源当前上限。
  - USER Token 只能修改名称、允许表、允许操作、启用状态、过期时间；`dataSourceId`、`ownerType`、`ownerUserId`、`grantId`、`grantVersion`、输入插件不可改。超出当前授权/数据源上限返回 403 `FORBIDDEN`。
- `POST /api/admin/tokens/{id}/rotate`：
  - ADMIN Token：保持 V1.1 轮换。
  - USER Token：按归属用户/授权重新校验；新 Token 继承用户、授权、输入插件（`json`）和当前有效配置；旧 Token 撤销。不能用管理端把用户 Token 变成 ADMIN Token。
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
      "allowedOperations": ["INSERT", "SELECT"]
    }
  ]
}
```

- 不返回 `jdbcUrl`、`username`、密码、驱动、连接池、文件路径、内部 SQL 或其他连接信息。
- 无授权返回空 `items`，不返回 403；创建 Token 时才会因无授权失败。
- 已撤销授权不出现在 USER 列表；历史只在 ADMIN 授权页查看。
- 数据源停用时仍显示该授权但 `dataSourceEnabled=false`；不能创建 Token。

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
  "enabled": true,
  "expiresAt": "2027-01-01T00:00:00Z"
}
```

- `inputPluginCode` 在 USER 侧固定 `json`；可省略；传入非 `json` 返回 400 `PLUGIN_NOT_FOUND`/`PLUGIN_OPERATION_UNSUPPORTED` 的现有错误语义。
- 归属用户从会话取得；请求中的 `ownerType`/`ownerUserId`/`grantId`/`grantVersion` 一律拒绝为 400 `VALIDATION_ERROR`（如字段通过未知字段校验）。
- 数据源必须属于当前用户当前有效授权；表必须在授权表内；操作必须在授权操作和数据源上限内；无授权返回 403 `FORBIDDEN`；授权撤销/不存在返回 403；表/操作越界返回 403。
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
  "enabled": true,
  "expiresAt": null
}
```

- 不能改 `dataSourceId`、`ownerType`、`ownerUserId`、`grantId`、`grantVersion`、`inputPluginCode`；请求出现这些字段返回 400（或忽略前先拒绝，最终实现必须明确且不能静默修改）。
- 只能编辑自己未归档的 Token；他人/不存在/已归档 404 `NOT_FOUND`；已撤销 Token 409 `TOKEN_REVOKED`。
- 表/操作必须在当前授权及数据源上限内；授权必须仍是当前有效且版本匹配；失败 403/409，不能部分保存。
- 编辑 Token 不改变 Token 的归属或授权；若要换数据源/授权，必须先撤销/删除旧 Token 再创建。
- 成功后同事务写 `TOKEN_UPDATE` 审计；响应不含明文。

### 4.8 轮换我的 Token

```http
POST /api/me/tokens/{id}/rotate
```

- 行为复用 V1.1 `rotate`：新建 Token 行、旧 Token 撤销、返回新明文一次；不改变旧 Token 的 HTTP 幂等语义（当前接口本身无幂等键）。
- 重新检查归属用户启用、当前授权有效/当前指针/版本、授权表/操作和数据源上限；授权已收缩或已失效时拒绝，不能生成超出新授权的 Token。
- 新 Token 继承归属用户、归属类型、授权、数据源、输入插件、表/操作/启用/过期配置；保留现有 `expiresAt`，不自动续期。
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

## 5. 数据执行侧（不新增 HTTP 入口）

### 5.1 `/api/v1/data`

保留 `Authorization: Bearer <machine token>` 和现有请求体，不新增用户身份参数。运行时逐步强制：

1. 机器 Token 必须有效、启用、未撤销、未过期。
2. 用户 Token 的归属用户必须存在且启用；关联授权必须是当前授权，当前指针指向同一授权，Token 的 `grantVersion` 等于当前版本。
3. 有效操作 = `数据源 allowedOperations ∩ 授权 allowedOperations ∩ Token allowedOperations ∩ 插件支持操作`。
4. 有效表 = `授权 allowedTables ∩ Token allowedTables`；再经 `PhysicalTableResolver` 解析请求表；请求表必须与解析后的真实对象一致。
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

### 5.2 旧 `/api/insert`

保留 `X-API-Key`、`{code,message}` 数值合同、`code=0` 成功和 400 约束错误映射。新增数据源 `allowedOperations` 的 INSERT 检查：

- 旧 API Key 的 `ApiKeyService.create/update` 在数据源不允许 INSERT 时不得新建/继续启用该 Key；管理端是配置校验，返回 400 `VALIDATION_ERROR`（字符串错误结构）。
- 旧 `/api/insert` 在 worker 执行前重查数据源启用和 INSERT 上限；数据源移除 INSERT 后返回旧数值合同中的 403 非 0 错误，不写入目标库。
- 旧 API Key 无用户归属、授权版本、用户停用语义；不得把它们伪装成用户 Token。

## 6. 审计动作清单

| 动作 | 操作者 | 对象 | 摘要/边界 |
|---|---|---|---|
| `DATA_SOURCE_GRANT_CREATE` | ADMIN | data_source_grant | userId、dataSourceId、版本、操作集合 |
| `DATA_SOURCE_GRANT_UPDATE` | ADMIN | data_source_grant | 版本、影响 Token 数量；不写表/凭据敏感内容 |
| `DATA_SOURCE_GRANT_REVOKE` | ADMIN | data_source_grant | 版本、影响 Token 数量 |
| `TOKEN_CREATE` / `TOKEN_UPDATE` / `TOKEN_ROTATE` / `TOKEN_REVOKE` / `TOKEN_DELETE` | ADMIN 或 USER（USER 需扩展审计上下文） | api_token | 归属用户/授权和前缀；绝不写明文/hash |
| `USER_UPDATE` | ADMIN | user | 停用/启用时增加失效用户 Token 数量（保持既有字段） |
| `DATASOURCE_UPDATE` | ADMIN | data_source | 操作上限集合变更；不冒充授权变更 |

## 7. 并发/事务/锁边界（接口层提示）

- 授权创建依赖当前授权指针的主键唯一性，不使用“先查后插”。
- 授权编辑/撤销的 `version` 检查与写入、关联 Token 失效、成功审计同事务；版本冲突 409 `VERSION_CONFLICT`。
- 用户 Token 创建/更新/轮换的锁顺序：用户行 → 当前授权/授权行 → Token 行（id 升序）；管理端用户 Token 管理遵循相同顺序。
- Token 创建/轮换与授权编辑/撤销、用户停用、数据源上限变更的并发结果见设计文档第 9 节；不能产生绕过新授权的有效凭据。
- 数据面排队重查继续沿用现有 worker 路径；不新增强制回滚、JVM 表锁或自动重试。

## 8. 兼容性

- 保留现有 `GET /api/admin/tokens`、`/page`、`POST`、`PUT`、`DELETE`、`/rotate`、`/delete` 路径和 V1.1 字段。
- 保留现有 `DELETE /api/admin/tokens/{id}` 表示撤销；软删除仍是 `/delete`，不是物理删除。
- 保留 `api_token_archive` 与历史调用日志；归档 Token 的归属（历史 ADMIN）和引用不被删除。
- 旧 `/api/admin/api-keys` 和 `/api/insert` 继续工作；旧接口的字符串/数值错误差异不因 V1.2 改变（当前 `api_key` 管理端走字符串错误，`/api/insert` 走数值错误）。
- 数据源已有默认全部 CRUD；升级后现有管理员 Token、用户（如果有历史数据）和旧 API Key 不因新字段突然中断。
- `lastUsedAt`、数据调用日志的 owner/catalog/schema 不作为本版承诺。

## 9. 页面交互对应

- 数据源配置表单增加“允许操作”；保存后管理端列表/编辑显示上限。
- 用户与授权 → 数据源授权：选择 USER，展示当前/历史授权；新增/编辑/撤销；编辑前提示 Token 失效；表来自真实元数据，操作只能选数据源上限。
- 管理端 Token 页增加归属用户/类型筛选和展示；用户 Token 的数据源/归属只读；管理端 Token 创建只创建 ADMIN。
- USER “我的数据源”只显示 `/api/me/data-sources` 的安全投影；“我的 Token”使用 `/api/me/tokens/**`，创建/编辑只能选授权范围，输入插件固定 `json`，默认有效/已撤销/全部、单个/批量软删除保持 V1.1。
- 前端隐藏按钮不替代后端校验；所有上述限制必须同时在后端执行。

## 10. 未在本版接口中引入的内容

- 不新增应用/组织/租户、成员、自定义角色、字段级/行级权限、审批流、权限 DSL。
- 不新增浏览器可调用的“切换归属用户”或“代创建用户 Token”接口。
- 不新增 Token 物理删除接口；不新增 USER 授权历史恢复接口。
- 不新增 `/api/me` 输入插件列表或用户自定义插件接口。
- 不修改旧 `/api/insert` 的数值响应结构；不将旧 API Key 升级成用户 Token。
- 不新增数据面 HTTP 入口；权限检查是在现有入口内增加。

## 11. 复验入口（设计阶段不执行）

- OpenAPI 在接口实现前补齐，operationId 唯一；本文件是契约来源之一。
- 第 2/3/4 步分别以 H2 合同测试 + 真实 MySQL 专项 IT 验证本文件中的字段、错误、版本、事务和并发；第 6 步做完整验收。
- 本步骤不创建 SQL/Java/Vue 文件；接口和实现若在后续 review 调整，必须同步更新本文件和设计/验收计划。

## 12. 评审确认项

见设计文档第 13 节；其中接口直接相关的默认值是：

1. `/api/me/**` 仅 USER；ADMIN 走 `/api/admin/**`。
2. 新建授权目标为 USER；提升为 ADMIN 的账号保留历史/当前授权和已有 Token，但不再新增自助 Token。
3. ADMIN 不能创建归属他人的 Token；可编辑/轮换/撤销/软删除用户 Token，不能改归属/授权/数据源。
4. USER 自助 Token 操作写入同一审计表（actor=USER）；若需要独立审计表需改为新表。
5. USER Token 输入插件固定 `json`。
6. 数据源停用后重新启用不自动撤销已有用户 Token，重新启用后按当前授权重新可用。
7. 管理员停用/降级不自动撤销其创建的 ADMIN Token；仅显式撤销。
8. USER 页面不展示已撤销授权历史（ADMIN 授权页展示）。
