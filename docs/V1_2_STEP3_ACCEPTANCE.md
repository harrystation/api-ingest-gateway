# V1.2 Step 3 验收记录

状态：**已实现并完成 H2、真实 MySQL、并发、OpenAPI 和隔离打包验证，等待 review。** Step 3 包含 V8、用户 Token 归属、USER 自助接口、管理端用户 Token 兼容和关联失效；不包含 Step 4 的运行时授权交集、`POST /api/v1/table-info` 执行、排队重查或完整前端。**Step 3 不能独立部署。**

## 基线与提交

- 基线：`a788dd4`（Step 2 review 修复，迁移 V1～V7，工作区干净）。
- 实现提交：`133db70`（V8、Token 归属、USER 自助接口、管理端兼容、关联失效）。
- 测试提交：`4b83fa1`（H2 合同/迁移/并发、真实 MySQL IT、Step 3 MySQL 脚本）。
- 文档提交：`283f795`（API、设计、验收计划和 OpenAPI 补充）。
- 补充修复：`b65bb1c`（ADMIN Token 写入按 `data_source → api_token` 顺序锁定）。
- 验收提交：本提交。
- 未修改 V1～V7；未提升 `backend/pom.xml` 版本（仍为 `1.1.0`）；未重启、未推送、未部署、未改现有运行服务器。

## 工作区状态

验收提交后 `git status --short` 为空；当前运行进程未停止，服务器文件未改动。本步未进入第 4 步。

## 实现接口

- USER 投影：`GET /api/me/data-sources`、`GET /api/me/data-sources/{dataSourceId}/tables`、`GET /api/me/data-sources/{dataSourceId}/columns`。
- USER Token：`GET /api/me/tokens/page`、`GET /api/me/tokens/{id}`、`POST /api/me/tokens`、`PUT /api/me/tokens/{id}`、`POST /api/me/tokens/{id}/rotate`、`POST /api/me/tokens/{id}/revoke`、`POST /api/me/tokens/{id}/delete`、`POST /api/me/tokens/delete`。
- ADMIN 兼容：`/api/admin/tokens` 创建只创建 ADMIN；`/api/admin/tokens/page` 增加 `ownerType`/`ownerUserId` 筛选；可查看/编辑/轮换/撤销/软删除 USER Token，但不改归属、授权或数据源；ADMIN Token 保持 V1.1 配置编辑/轮换/撤销。
- 响应增加归属/授权/`allowTableInfo`/当前有效范围字段；有效范围是展示值，不替代 Step 4 运行时鉴权。
- `/api/me/**` 只接受 USER 会话；ADMIN 403、机器 Token 401、首次未改密 403 `PASSWORD_CHANGE_REQUIRED`。

## V8与历史兼容

- V8 在 `api_token` 增加：`owner_type`、`owner_user_id`、`grant_id`、`grant_version`、`allow_table_info`。
- CHECK：`owner_type IN ('ADMIN','USER')`；ADMIN 三个归属字段同时 NULL，USER 同时非 NULL；至少一项能力（CRUD 非空或 `allow_table_info=true`）。
- FK：`owner_user_id → sys_user`、`grant_id → data_source_grant`，以及 `(grant_id, owner_user_id, data_source_id) → (id, user_id, data_source_id)` 复合 FK。
- 索引：`(owner_user_id,id)`、`(grant_id,revoked_at)`。
- 历史 `api_token` 全部回填为 `owner_type=ADMIN`、owner/grant/version 为 NULL、`allow_table_info=false`；hash、prefix、表/操作、过期、撤销、归档和日志保留。旧 API Key 不变成用户 Token，不获得 table-info。
- H2 `UserTokenMigrationTests` 覆盖 V7→V8 历史回填、ADMIN 形态 CHECK、跨用户/授权复合 FK、能力 CHECK；真实 MySQL `MySqlMigrationVerifier` 覆盖空库 V1→V8、V1→V8 升级、V5→V6、V6→V7、V7→V8 和重复启动。

## 归属隔离

- USER Token 的 owner、grant、grantVersion、dataSource、`json` 插件由服务端从会话/当前授权设置；客户端出现的 owner/grant/plugin/dataSource 字段按未知/不允许字段拒绝。
- USER 列表、详情、编辑、轮换、撤销、单删、批删均以当前会话用户 id 做 SQL 归属条件；他人/不存在/已归档统一 404，不暴露存在性。
- 批量删除按 id 升序加锁，最多 100 个；出现他人/不存在/已归档 id 时返回 404 并整批回滚；未撤销 id 返回 409 并整批回滚。
- ADMIN 可查看/管理 USER Token，但创建仍只能 ADMIN；管理端不能把 USER Token 改成 ADMIN 或改归属/授权/数据源。
- 用户提升为 ADMIN 不改变既有 Token 的 `owner_type=USER`；不再新增 `/api/me` 自助创建，ADMIN 仍可管理既有用户 Token。

## 授权/用户变更失效

- 授权编辑与撤销在同一事务内撤销该授权关联的全部未撤销 USER Token，并写成功审计；摘要含实际新撤销数量 `userTokensRevoked`。旧 Token 保持撤销，重新授权不会恢复。
- 用户从启用改为停用在同一事务内撤销该用户全部 USER Token；只撤销 USER 归属 Token，ADMIN Token 不受影响；重新启用不恢复旧 Token。`USER_UPDATE` 审计记录实际数量。
- 数据源停用只暂停：不撤销用户 Token；`/api/me/data-sources` 不返回该数据源；重新启用后授权仍满足时恢复显示，Token 行保持原撤销状态。
- 用户失去授权后仍可撤销/删除自己已撤销的 Token（只校验身份、归属、状态，不要求授权仍有效）。
- 已撤销 Token 不能编辑、重新启用或轮换；轮换新 Token 不续期、不扩大权限。
- Step 3 未把数据面运行时授权交集/排队重查接入；新用户 Token 的保护依赖 Step 4。因此 Step 3 不能部署。

## 事务与锁顺序

- USER Token 创建/编辑/轮换：`data_source → sys_user → data_source_grant_current → data_source_grant → api_token`。
- 授权编辑/撤销：`data_source → sys_user → current → grant → api_token`，Token 撤销与授权版本、成功审计同事务。
- 用户停用：`sys_user`（已由用户更新锁定）→ `api_token`。
- ADMIN 管理 USER Token：复用同一顺序；ADMIN 自己的 Token 创建/编辑/轮换：`data_source → api_token`；单独撤销/软删除只锁 Token。
- 目标 JDBC 元数据校验在元数据库行锁外；提交前按锁定 DS/用户/当前指针/授权/Token 重查，版本过期返回 `TOKEN_CONFIG_CHANGED`。Token 创建/编辑的目标表校验不持有元数据库行锁。
- 成功审计与业务同事务；失败审计独立事务；USER 操作 actor 记录真实 USER，失败审计对象类型为 `api_token`。

## H2全量

命令（`backend` 目录）：`.\mvnw.cmd -q test`。

- 退出码 0；**52 个 H2 测试类、267 项通过，0 失败、0 错误**。
- 构成为 V1.1 229 项 + Step 2 20 项 + Step 3 18 项。
- Step 3 新增 H2：
  - `UserTokenApiTests`：8（投影/列 table-info、生命周期与补丁、归属隔离/ADMIN 管理、认证边界/严格字段、创建范围/table-info-only、授权失效、用户停用/数据源暂停、失去授权清理、失败审计）。
  - `UserTokenConcurrencyTests`：9（创建 vs 授权编辑/撤销/数据源能力收缩；轮换 vs 授权编辑；轮换 vs 用户停用；授权批量撤销 vs 轮换；ADMIN+USER 同时编辑；软删除 vs 撤销；软删除与轮换不同 Token；最终数据库状态）。
  - `UserTokenMigrationTests`：1（V7→V8 回填与约束）。
- 最终一次全量在补充 ADMIN Token 数据源锁后重新执行；`UserTokenApiTests` 同时单独复跑通过。
- MySQL IT 由环境变量启用，不计入 H2 的 52/267。

## 真实MySQL专项

配置从本地隔离测试 JSON 程序化读取，凭据只进入进程环境变量，不写入 Git、报告或命令参数。使用随机临时 schema，脚本和测试 `@AfterAll` 清理；未使用生产库、未停止共享 MySQL。

- 命令：`powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-v12-step3-mysql.ps1 -ConfigPath '<隔离测试配置>'`。
- MySQL 8.3.0：空库 V1→V8、重复启动 0、V1→V8 升级、V7→V8 历史回填均通过（`empty_schema migrations=8`、`V7_to_V8=PASS`）。
- `MySqlUserTokenIT`：3 项通过（授权编辑撤销用户 Token 而 ADMIN Token 不受影响；用户停用撤销 Token、数据源暂停不撤销；owner 形态/跨用户授权 FK/能力 CHECK）。
- 回归：Step 2 `MySqlGrantIT` 3 项通过；`MySqlLastAdminIT` 2 项通过。
- 临时 schema 均清理；目标 schema 由 IT 创建和 `@AfterAll` 删除。

## OpenAPI和打包

- OpenAPI：`1.2.0-step3`，**55 paths / 72 唯一 operationId**；新增 10 个 `/api/me/**` path、11 个 operationId，ADMIN token page 增加归属筛选，Token schema 增加归属/授权/`allowTableInfo`/有效范围。YAML 解析与 operationId 唯一性检查通过。
- 隔离打包：复制 `backend`（排除 `target` 与运行中数据库文件）后在临时目录执行 `.\mvnw.cmd -q -DskipTests package`，退出码 0。
- 临时产物：`ai-ingest-gateway-1.1.0.jar`，**31,465,349 bytes**，SHA-256：
  `6E6A953C8FDAA5C1BB8AD902C63CE1B1D0BB41EA1982E1D3FCE874F2BB3BC549`。
- 标准 `backend/target` 打包仍被 Step 2 前已存在的运行 `java` 进程（PID 33308）锁定；未停止进程、未改服务器。临时目录复制时运行中的 `ingest-meta.mv.db` 文件仍被占用，但该文件不参与打包，构建成功。
- 未提升版本、未发布 JAR。

## 尚未实现的第4步内容

- `POST /api/v1/table-info` 数据面执行、DDL/样本/最终有效权限。
- `/api/v1/data` 创建与运行时的 `数据源 ∩ 用户当前授权 ∩ Token` 运行时交集、表物理身份交集、table-info 三层判断。
- 数据面/table-info 排队后的授权、用户、Token、数据源版本重查和匹配拒绝。
- Step 3 新用户 Token 在数据面的完整保护依赖上述内容；本步只保证 Token 配置/归属/关联失效，不能把 Step 3 单独部署。
- 完整 ADMIN/USER 前端（Step 5）。

## 已知问题

- 标准 `mvn package` 在 `backend/target` 被既有运行进程锁定；本次以隔离源目录打包验证，未处理运行进程。review/部署前需在允许的维护窗口重新执行标准打包。
- Step 3 新用户 Token 仍可能被现有数据面按 Token 自身表/操作鉴权，尚未与授权/用户状态做运行时交集；在 Step 4 接通前不得部署或对外开放。
- H2 受控交错中，软删除与同 Token 撤销竞争时，撤销可能因幂等语义返回成功或 404；两种顺序的最终状态均为已归档/已撤销，测试已断言最终数据库状态。
- “批量撤销 vs 单个轮换”的批量路径采用授权撤销（一次撤销该授权下全部用户 Token）覆盖；Step 3 未新增批量撤销 Token 接口。
- 未做真实多实例集群、浏览器/前端、生产网络或部署验证；未验证 Step 4 数据面路径。

## Direct review fixes after 61b6dc4

- Fixed three boxed Long identity comparisons: owner checks in edit/rotate and current-grant equality in response mapping. Values are compared using Objects.equals.
- USER-token edits and rotations (including ADMIN management paths) compare locked token configuration with the validated snapshot. Changes to name, tables, operations, enabled, expiresAt or allowTableInfo return409 TOKEN_CONFIG_CHANGED; stale values are not written or copied into a newly rotated token. Rotation rechecks expiry under the token lock. An unchanged disabled token may rotate but remains disabled.
- Added a large owner ID1001001/grant ID2001001 fixture and controlled config-change-before-lock tests. Updated the prior dual-editor test: one succeeds, the stale writer receives an explicit conflict, ownership is preserved.
- H2 full suite:269 tests passed. Expanded isolated MySQL run: MySqlUserTokenIT3 + UserTokenConcurrencyTests11 passed. No migration, version bump, deployment or server changes.
- The MySQL verification wrapper now includes the concurrency regression class. Historical full-suite267 count above is retained as the pre-fix baseline.
