# V1.2 Step 2 验收记录

状态：**已实现并完成 H2/真实 MySQL 验证，等待 review。** 本步骤不包含 USER 自助 Token、Token 归属/授权失效、`/api/v1/table-info` 执行、运行时数据面能力拦截或完整前端；不得把 Step 2 单独部署到服务器。

- 运行基线：`7538e7f`（v1.1.0，迁移 V1～V6）
- Step 1 合同提交：`b5edafa`；契约细节补充：`476d68d`
- Step 2 实现提交：`0c2cd21`（V7、数据源能力字段、ADMIN 授权后端）；严格拒绝未知/服务端管理字段：`1f81afc`；本轮 review 修复（更新能力补丁、effective 失效、删除竞争映射、测试/文档）追加提交
- 当前版本号/部署：未修改 `VERSION`，未升级、未重启、未部署。

## 1. 本步实现范围

- V7：`data_source.allowed_operations_json`、`data_source.allow_table_info`；`data_source_grant`、`data_source_grant_current` 及当前指针复合外键。
- 数据源创建/更新：省略 `allowedOperations` 默认四项、省略 `allowTableInfo` 默认 false；更新省略保留；显式 `[]`/`false` 才清空/关闭；显式 null 按省略处理；两者都无能力 400。
- ADMIN 授权接口：创建、列表/历史、详情、编辑、撤销；路径、错误码、版本冲突、审计和响应形态见 API 契约第 3 节。
- 真实 JDBC 表身份校验：授权表经 `PhysicalTableResolver` 解析并保存规范 `catalog/schema/table`；跨 schema/大小写/重复物理身份按真实元数据判断；校验不在元数据库行锁内。
- 数据源删除引用保护：存在任意授权历史时返回 409 `DATASOURCE_IN_USE`，`details.dataSourceGrants` 给出引用数量。
- 事务与并发：数据源/用户/当前指针/授权按相对顺序加锁；版本重查；成功审计同事务；失败审计沿用既有独立事务。
- Step 2 阶段边界：授权编辑只递增版本/写审计；不创建 V8，不写 Token 关联字段，不执行“编辑授权使关联用户 Token 失效”，不声称为 Step 2 已验收。数据源能力只保存配置，未接运行时限制。
- V1～V6 未修改；未创建 V8；未修改服务器、生产元数据库或运行进程。

## 2. H2 验证

命令（backend 目录）：

```powershell
.\mvnw.cmd -q test
```

结果：

- 退出码：0
- H2 测试类：49 个（不含 `*IT` 类）
- H2 测试：**249**，失败 0，错误 0（229 项 V1.1 基线 + 20 项 Step 2 新增）
- Step 2 新增 H2 测试 20 项：
  - `DataSourceCapabilityApiTests`：3
  - `DataSourceGrantApiTests`：9
  - `DataSourceGrantAuditTests`：1
  - `DataSourceGrantConcurrencyTests`：5
  - `DataSourceGrantDeletionRaceTests`：1
  - `DataSourceGrantMigrationTests`：1

覆盖重点：

- 历史/默认/显式空/显式 false/重复操作/未知操作/仅 table-info/空能力拒绝。
- 数据源删除被授权历史引用阻止；删除历史保留。
- 授权 CRUD、历史保留、重新授权新 ID、版本冲突、当前唯一、用户/角色/停用/数据源停用/表不存在/跨 schema/重复物理表/仅有 table-info。
- 更新能力补丁语义：省略/null `allowedOperations` 保留现有 CRUD、省略/null `allowTableInfo` 保留原值；显式 `[]`/false 收缩；全清空 400 且版本/成功审计不变；事务内与锁定授权合并，过期版本不能覆盖。
- 有效能力按数据源当前上限求交，不静默改写保存值；已撤销、非当前指针、目标用户停用、数据源停用时 effective 为空/false，恢复启用/当前后重新按交集计算。
- 数据源删除引用检查后发生并发授权插入时，FK 保护数据，DELETE 映射为 409 `DATASOURCE_IN_USE`（非 500）。
- 当前指针复合外键拒绝跨用户/跨数据源错配。
- 管理员/用户/未登录/首次未改密用户的授权接口边界；请求中出现 `id`/`userId`/`dataSourceId`/`createdBy` 等服务端管理字段时 400；响应不含连接凭据。
- 成功审计同事务；创建/编辑/撤销的成功审计失败时业务与指针回滚，并留下独立失败审计。
- 可控交错：两个创建、两个同版本编辑、编辑与撤销竞争、提交前数据源版本过期；元数据读取被阻塞时数据源行锁仍可更新（锁外校验）。
- H2 Flyway V6→V7：旧数据源 CRUD 回填、`allowTableInfo=false`、旧 Token 保留、授权表/当前指针可用。

## 3. 真实 MySQL 验证

隔离配置从本地测试 JSON 程序化读取，凭据仅进入当前进程环境变量，未写入 Git/报告/命令参数。测试使用随机临时 schema；脚本最终删除元 schema，测试 `@AfterAll` 删除目标 schema。未使用生产库，未停止共享 MySQL。

### 3.1 迁移验证

命令：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-mysql-migration.ps1 `
  -ConfigPath '<隔离测试配置>'
```

结果：退出码 0，MySQL `8.3.0`。

- 空 schema：7 个迁移成功（V1～V7），重复启动迁移数 0。
- V6→V7：执行 1 个迁移成功；旧 Token 行保留；数据源能力回填；不自动创建授权；授权表/当前指针为空。
- 升级重复启动：迁移数 0；旧密码哈希和旧数据源/Token 保留。
- 输出含 `V5_to_V6=PASS`、`V6_to_V7=PASS`、`RESULT=PASS`。

### 3.2 授权运行验证

命令：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-v12-step2-mysql.ps1 `
  -ConfigPath '<隔离测试配置>'
```

结果：退出码 0，`RESULT=PASS`；`MySqlGrantIT` 3 项通过，失败 0、错误 0。

- 真实 MySQL 元数据库 + 真实 MySQL 目标 schema。
- 数据源能力创建/响应、授权创建/唯一冲突、编辑版本递增/冲突、撤销清指针/历史保留、成功审计。
- MySQL 上授权更新省略能力字段保留、用户/数据源停用与恢复、撤销后的 effective 失效。
- 历史授权阻止数据源物理删除。
- 当前指针复合外键拒绝跨用户/跨数据源错配。
- 可控制交错的两个并发创建只有一个当前授权（H2 和 MySQL 均通过）。

## 4. 迁移与历史兼容

- V7 只新增能力字段/授权表/当前指针；V1～V6 未改。
- 历史数据源 `allowed_operations_json` 回填 `["INSERT","SELECT","UPDATE","DELETE"]`，`allow_table_info=false`。
- 历史 Token 保持 ADMIN、既有软删除/归档行为不变；本步不增加 token 字段，也不改变 Token 数据面行为。
- 不自动创建/启用授权；写入授权必须走 ADMIN 接口并完成真实表校验。
- 当前版本仍为 v1.1.0；Step 2 不具备独立发布条件。
- V7 的 CHECK 仅做 `allow_table_info = TRUE OR allowed_operations_json <> '[]'` 字面保护；不解析 JSON，不证明操作列表合法、无重复、顺序正确或为数据源子集。JSON/操作/表集合语义由服务端严格校验，文档不把该 CHECK 夸大为语义约束。

## 5. 并发、锁和元数据边界

实现顺序：

```text
data_source（需要时）
→ sys_user（目标/归属用户）
→ data_source_grant_current
→ data_source_grant
```

- 创建：锁外读取/目标表元数据校验；事务内锁数据源 → 用户 → 当前指针，再插入授权/指针。
- 编辑：先锁数据源 → 用户 → 当前指针 → 授权；提交前重查数据源版本/状态、授权当前/版本等。
- 撤销：提前校验后按用户 → 当前指针 → 授权加锁；事务内撤销授权并删除当前指针。
- 目标 JDBC 连接/元数据校验不持有元数据库行锁；测试通过阻塞元数据校验后仍能完成数据源更新，随后授权创建因版本过期被拒绝，证明未把目标网络等待放入行锁。
- 目标表结构没有跨目标库版本；Step 2 保存的是配置校验时的规范物理身份；未来执行仍需解析。未宣称元数据库与目标业务库分布式事务。

## 6. OpenAPI 与打包

### 6.1 OpenAPI

- `docs/openapi.yaml` 版本：`1.2.0-step2`。
- 解析检查：45 paths、61 operations、operationId 唯一 61 个；无重复。
- 新增已实现接口：数据源能力字段、4 个授权接口（列表/创建/详情/编辑）与撤销、授权请求/响应 schema。
- OpenAPI 已同步：更新能力省略/null 保留、显式 []/false 收缩；effective 失效条件；当前指针复合外键/锁语义仍按 Step 1 合同。
- 未提前加入：`/api/me/**`、`/api/v1/table-info`；OpenAPI 中这两个未来接口均不存在。
- OpenAPI 描述明确说明 Step 2 未实现 Token 关联/失效和 table-info 执行。

### 6.2 打包

- 标准 `mvn package` 在 repackage 阶段失败：`backend/target/ai-ingest-gateway-1.1.0.jar` 被一个在 Step 2 开始前已存在的 `java` 进程（PID 33308，启动时间 2026-12-23 10:49）锁定；未停止该进程，也未修改服务器配置。
- 为避免影响运行进程，复制当前 `backend` 源码到临时目录（不复制 `target`）后执行 `mvnw.cmd -q -DskipTests package`，结果退出码 0。
  - 临时产物：`ai-ingest-gateway-1.1.0.jar`
  - 大小：31,422,304 bytes
  - SHA-256：`E2D6CA15E86577CB10ACFC673304C1615373A865918D3506CA93F5E685634146`
- 该打包问题不是代码编译失败；后续 review/部署前需在运行进程停用或允许的维护窗口重新执行标准打包。未触碰/停止现有服务。

## 7. 已知问题与未验证项

- Step 2 不实现 USER `/api/me`、Token 归属/授权版本、授权编辑/撤销对 Token 的失效、`/api/v1/table-info`、运行时数据源能力拦截和完整前端。
- 因此本步不能单独发布；旧 Token 尚未受新增数据源上限约束，数据库中的授权记录也尚未成为数据面执行许可。
- 授权编辑/撤销审计摘要暂不包含“影响 Token 数量”（Step 3 接入 V8 后补充）。
- 真实 MySQL 的并发验证使用受控交错和随机临时 schema；未测试真实多实例集群。
- 标准 `target` 打包被既有运行进程锁定，临时目录打包通过；未处理运行进程。

## 8. 停止点

本步骤仅完成 Step 2 实现、迁移、H2/MySQL 验证、OpenAPI 和文档；停在第 2 步等待 review。未开始 Step 3，未实现 USER 自助 Token、table-info 执行、运行时拦截或完整前端；未推送、未部署、未操作当前运行服务器或生产数据库。
