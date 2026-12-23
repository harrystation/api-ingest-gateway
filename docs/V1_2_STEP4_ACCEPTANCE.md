# V1.2 Step 4 验收记录

状态：**已实现并完成 H2、真实 MySQL、受控并发、OpenAPI 和隔离打包验证，等待 review。** Step 4 完成统一运行时授权、排队后重查、`/api/v1/table-info`、受控 DDL/样本/预算/日志、旧 `/api/insert` 的 INSERT 上限；未做完整 Step 5 前端、未部署、未推送、未修改运行服务器。

## 基线与提交

- 基线：`aba4e8f`（Step 3 review 修复；V1～V8，迁移 V1～V8）。
- 实现提交（运行时授权/数据入口）：`4f96017`。
- 实现提交（table-info）：`9ae7f23`。
- 测试提交（H2/并发/真实 MySQL）：`4c28926`。
- 验收/文档提交：本提交。
- 未修改 V1～V8，未新增迁移；未提升 `pom.xml` 版本（仍为 `1.1.0`）；未重启、推送、部署或改运行服务器。

## 实际实现

- 新增 `RuntimeAuthorizationService`/`RuntimeTokenAuthorization`，在 worker 开始前重新读取 Token、归属用户、当前授权、当前指针/版本、数据源和插件：
  - ADMIN Token：Token 生命周期 + 数据源当前能力 + Token 表/操作 + 插件操作。
  - USER Token：额外要求归属用户启用、授权未撤销、当前指针指向同一授权、owner/source/grant 一致、Token grantVersion 等于当前版本；有效表为 Token 表 ∩ 当前授权表（经真实物理身份），有效结构查看为数据源/授权/Token 三层 table-info 交集。
  - 未知归属、缺失归属字段、损坏权限配置 fail-closed；用户提升为 ADMIN 不扩大既有 USER Token。
  - 展示用 `ApiTokenResponseMapper` 不作为鉴权依据；展示端遇到损坏 grant 配置返回空有效范围而不是信任展示值。
- `/api/v1/data` 在入口必要初检后，worker 重查上述状态，再按真实物理表身份解析请求表，执行 CRUD；原有调度、事务、影响行数、结果/响应预算、取消、提交不确定语义保留。
- 旧 `/api/insert` 仍使用 X-API-Key/INSERT-only 和数值错误合同；`ApiKeyService.create/update` 在数据源关闭 INSERT 时拒绝新建/继续启用；worker 重查数据源启用和 INSERT 上限。
- 新增 `POST /api/v1/table-info`：
  - 仅机器 Bearer；独立严格 JSON（仅 table/catalog/schema/requestId/includeSample），拒绝 CRUD 字段/未知字段/重复 key/尾随内容/非法 UTF-8/错误类型；`includeSample` 显式 null 也拒绝。
  - 解析到真实物理对象后检查 table-info 三层交集；表不存在/无权相同 403 安全消息；`includeSample=true` 无有效 SELECT 时在获取目标连接前拒绝整个请求。
  - 响应包含真实表身份、带 primaryKey 标记的列、primaryKeys、参考 DDL、`ddlSource`、`ddlExact`、样本、`effectivePermissions`（仅本次调用快照）。
  - 原生 DDL 仅对 MySQL 兼容方言使用已解析对象的 `SHOW CREATE TABLE`；驱动明确不支持/方言不支持回退有界 JDBC 元数据 DDL；视图无原生 DDL 返回 NONE；超时/取消/连接/权限/目标 SQL 错误传播，不回退。
  - 样本最多 10 行，空表空数组，超过 10 行 `truncated=true`；类型不支持按契约 422；不写目标 DDL/DML。
  - 整个响应（列/主键/DDL/权限/样本/外壳）受 `data.select.max-response-bytes` 限制；DDL 读取/生成有界；复用现有接收预算、`DataExecutionPool`、DeferredResult、执行预算、Statement timeout、取消和连接释放。
  - `data_call_log` 记录 `operation=TABLE_INFO`、表名、状态、样本行数、耗时和脱敏错误；不记录 DDL/列清单/样本值/Token/连接信息；不写管理审计，不更新 `last_used_at`。
- 现有 LogsView 的 operation 筛选源码加入 `TABLE_INFO`；CRUD `DataOperation` 枚举保持四类。

## 测试结果

### H2

命令（`backend`）：`.\mvnw.cmd -q test`。

- **57 个 H2 测试类、294 项通过，0 失败、0 错误。**
- 构成为 V1.1 229 + Step 2 20 + Step 3 20 + Step 4 25。
- Step 4 新增 25 项：
  - `Step4RuntimeAuthorizationTests`：5（ADMIN/USER 数据源上限、owner/grant/version、物理表交集、角色提升、未知归属/坏配置、源停用）。
  - `TableInfoApiTests`：8（结构/DDL/有效权限、样本 0/10/11、仅 table-info/SELECT-only、缺失/越权 403、大小写、USER 运行时失效、严格 JSON/认证、BLOB 样本、整体预算、源停用、TABLE_INFO 日志/无管理审计/last_used_at）。
  - `Step4LegacyCapabilityTests`：2（API Key 配置与旧接口 INSERT 上限/数值错误、无 INSERT 数据源不能建 Key）。
  - `Step4QueueRecheckTests`：8（排队后授权撤销/编辑、用户停用、DS 操作收缩、Token 配置修改、table-info 的授权/DS/Token tableInfo 收缩；拒绝后未获取目标连接/未执行样本/未写目标）。
  - `ReferenceDdlProviderTests`：2（原生超时不回退、显式不支持才回退）。
- Step 4 不新增 H2 测试类中的 MySQL IT；MySQL IT 由环境变量启用，不计入上述 57/294。

### 真实 MySQL

隔离配置从测试 JSON 程序化读取，凭据仅进入进程环境变量，不写入 Git/报告/命令参数；使用随机临时 schema，脚本/测试清理；未使用生产库、未停止共享 MySQL。

- Step 4 脚本：`powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-v12-step4-mysql.ps1 -ConfigPath '<隔离配置>'`，结果 `RESULT=PASS`。
  - V8 迁移基线：空库 V1→V8、重复启动、V1→V8 升级、V7→V8 通过。
  - `MySqlStep4IT`：4 项（原生 DDL + USER 运行时交集/DS 收缩/样本/授权撤销、排队后撤销、旧接口 INSERT 上限、跨 schema/停用用户拒绝）。
  - `MySqlUserTokenIT`：3 项（Step 3 回归）。
- Step 2 回归：`verify-v12-step2-mysql.ps1` 的 `MySqlGrantIT` 3 项通过；`MySqlLastAdminIT` 2 项通过。
- MySQL 8.3.0；目标元 schema 与目标 schema 均为随机临时 schema 并清理。

## 错误边界与兼容性

- 401 `UNAUTHENTICATED`：机器 Token 无效/过期/撤销/软删除、owner 停用、授权撤销/非当前/版本变化、未知归属/坏配置。
- 403 `FORBIDDEN`：操作/表/table-info/样本 SELECT 越权；表不存在/无权使用同一安全消息。
- 409 `TOKEN_CONFIG_CHANGED`：排队后 Token 数据源/插件变化；目标配置变化按工作进程重查。
- 503 `DATASOURCE_UNAVAILABLE`：数据源停用/不可用；队列遇到停用按现有语义取消。429/504/422/502 等沿用现有数据面/目标错误映射。
- 严格请求：非法 JSON/UTF-8/类型/未知/重复/尾随 400；媒体类型 415；响应超预算 422 `RESPONSE_TOO_LARGE`。
- 兼容：`/api/v1/data` 请求/响应、旧 `/api/insert` 数值错误/415/429/Retry-After、旧 API Key、历史 ADMIN Token 和 V1.1 管理接口不回退；Step 3 归属/轮换原子性/大 ID 修复保持；旧 API Key 不能调用 table-info。
- 未修改 server.properties、运行服务器、数据库数据或部署产物。

## OpenAPI、文档和打包

- OpenAPI：`1.2.0-step4`，**56 paths / 73 唯一 operationId**；新增 `/api/v1/table-info`、TableInfo request/result schemas、`ApiDataResponse` TABLE_INFO、data-call-log 的 operation 筛选加入 TABLE_INFO；machineBearer 明确覆盖 `/api/v1/table-info`。
- H2/MySQL 测试、`TABLE_INFO` 日志筛选源码、`V1_2_AUTHORIZATION_API.md`、设计、验收计划、执行计划和实施计划已同步。
- 隔离临时源目录打包：`ai-ingest-gateway-1.1.0.jar`，**31,502,164 bytes**，SHA-256：
  `C4DC0407A1F77B1DC944420A695053094BCBFB849E065D102E4DC71EA3FA5288`。
- 标准 `backend/target` 打包仍受 Step 2 前已存在的运行 `java` 进程（PID 33308）锁定；未停止进程、未改服务器。隔离复制时运行中的 `ingest-meta.mv.db` 被占用但不参与打包，构建成功。
- 本次未构建/部署前端静态产物；只更新了 LogsView 日志筛选源码，完整前端仍在 Step 5。

## 未完成项

- Step 5 完整 ADMIN/USER 前端（菜单、授权/数据源/Token 表单、归属/table-info 展示、日志 UI 构建产物）未实现。
- 未做真实浏览器、部署、多实例集群、生产网络或 Step 6 发布验收；本次只执行本地 H2/隔离真实 MySQL/隔离打包。
- 未修改/停止 PID 33308；未推送；未部署。

## 已知问题

- 标准 `backend/target` 打包被既有运行进程锁定，需允许的维护窗口重新执行；本次使用隔离源目录验证。
- 隔离复制时运行中 `ingest-meta.mv.db` 文件被占用，但不参与打包，构建成功。
- LogsView `TABLE_INFO` 筛选目前只在源码；旧静态前端产物需在 Step 5 构建/发布时更新。
- table-info 原生 DDL 只对 MySQL 兼容方言使用 `SHOW CREATE TABLE`；其他方言走有界 JDBC 元数据参考 DDL，视图无原生 DDL 时返回 NONE；`ddlExact=true` 不保证迁移完整复制索引/触发器/分区等关联对象。
- MySQL 验证使用单实例、随机临时 schema；未验证真实多实例/集群。
- 未声称控制 JDBC 驱动内部预取内存；只保证网关读取/构造/响应预算。

## Step 4 review 直接修复

基线 a66a5d0；未改 V1～V8、版本号、前端静态产物和运行服务器。

1. 修正复合主键顺序：读取 JDBC KEY_SEQ 排序，ResolvedTable 保留顺序，table-info primaryKeys 与元数据参考 DDL 共用该顺序。主键成员判断保持不变。非法/重复 KEY_SEQ 拒绝，不输出伪造顺序。
2. 修正 includeSample 省略行为：缺省填 false；显式 null、字符串、未知字段、重复字段及尾随 JSON 仍由严格解析器拒绝。
3. 新增 H2 全链路复合主键 (C,A)、无主键表测试；两者均省略 includeSample，验证默认不取样本。新增真实 MySQL 结构化主键顺序与原生 DDL 一致性测试。
4. 更正上文 Step 3 测试增量为 20；原总数 294 正确，原分项写 18 有误。

最终验证：
- 后端全量 296 tests，0 failures / errors / skipped，退出码 0。
- verify-v12-step4-mysql.ps1：退出码 0，RESULT=PASS；MySqlStep4IT 5 项、MySqlUserTokenIT 3 项均通过。使用隔离临时 schema，脚本负责清理；包含脚本既有迁移基线验证。
- 隔离源码副本 package：退出码 0，JAR 31,502,535 bytes。
- SHA-256：FD6787D76AA9EF6D0AE4AA640787583F3ECE995636D438E5B4336A5FAC93DB45。
- git diff --check 通过。
- 未重跑其他历史 MySQL 专项；未做新版浏览器验收；未推送、部署或停止既有运行进程。

下一步执行说明：V1_2_STEP5_EXECUTION_PLAN.md。Step 4 后端修复验证通过，允许进入 Step 5 前端开发；整体 V1.2 仍需 Step 5/6，不代表可直接发布。