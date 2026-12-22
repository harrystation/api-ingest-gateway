# Step 8 集成、故障、性能与发布验收

日期：2026-12-22

## 1. 版本、环境与隔离

- Step 7 review 修复基线：`c2123c3 feat(step7): ...`（本文件所在提交是 Step 8 验收提交；Step 8 没有新增业务接口或数据库迁移）。
- 认证/数据 schema：V5（V1 init、V2 foundation、V3 cleanup schedule、V4 settings state、V5 query indexes）。
- 后端：Java `17.0.21.1`，Spring Boot `4.2.1`，Maven `3.9.16`，H2 `2.5.252`（开发/自动化测试）。
- 前端：Node `v24.21.0`，pnpm `11.28.5`，Vite `6.4.6`，Element Plus `2.9.x`。
- 真实数据库：MySQL `8.3.0`，隔离测试配置从 `C:\Users\kylin\Desktop\工件\ai连接\rpa_fineReport填报入空_测试库.json` 程序化读取；凭据只进入当前进程环境变量，未写入 Git、脚本、命令参数、报告、截图或日志。
- 浏览器：Microsoft Edge `159.0.4402.72`；操作系统 Windows 11 `10.0.26300`。
- 端口隔离：默认应用端口 `3316` 未关闭任何既有服务；测试使用专用端口和随机 schema。所有 MySQL 测试 schema 以 `gateway_step8_`/`gw_s8_` 等前缀创建，执行后经前缀检查删除；本次清理 `remaining=0`。
- 数据隔离：目标业务 schema 由测试创建/删除，从未读取或修改既有业务表；目标业务表不进入元数据备份/恢复。

## 2. 结果摘要

| 验证 | 结果 |
|---|---|
| Step 7 review 修复收录 | PASS — `c2123c3`；驱动目录启动快照、配置缓存代次保护 |
| H2 全量后端 clean test | PASS — 192 tests，0 failures / 0 errors / 0 skipped（最终工作树） |
| 真实 MySQL V5 迁移（空库/旧数据/重复启动） | PASS — 空库 5 迁移；升级 1+4；重复迁移 0 |
| MySQL Step 7 HTTP IT | PASS — 3 项 |
| MySQL Step 8 HTTP 端到端 | PASS — 9 项有序测试 |
| MySQL Step 4/5/6 脚本 | PASS — Step4/5/6 均退出码 0；MySqlCrudIT/MySqlTableTransactionIT/MySqlConcurrencyIT 各 1 项 |
| 真实 Edge 浏览器 | PASS — 见第 11 节 |
| 故障注入矩阵 | PASS（受控层次逐项标注；未验证项单列） |
| 并发与资源稳定性 | PASS — 现有专项测试 + 性能运行时采样 |
| 30 分钟性能稳定性 | PASS（无已确认 SLO；实测容量见 [PERFORMANCE_REPORT.md](PERFORMANCE_REPORT.md)） |
| 真实打包应用优雅停机 | PASS — 在途 200、排队/新请求 `SERVICE_DRAINING` |
| 备份/恢复/迁移演练 | PASS — [BACKUP_RESTORE.md](BACKUP_RESTORE.md) |
| 多实例边界 | 限制已验证；**不作为 V1 发布目标**；见第 10 节 |
| OpenAPI / API 契约 | PASS — Redocly 0 错误 0 警告；补齐 54 个唯一 `operationId` |

## 3. 基础回归与契约

最终命令（Step 8 验收提交所在工作树）：

```powershell
cd backend
.\mvnw.cmd clean test
.\mvnw.cmd -q -DskipTests package

cd ..\frontend
pnpm build
node --test --test-concurrency=1 tests/session-race.test.mjs

cd ..
git diff --check
```

结果：

```text
H2 tests: 192（Step 8 新增 Step8ContractTests 2 + Step8FaultInjectionTests 3；failures 0 / errors 0 / skipped 0）
Frontend session race: tests 7, pass 7, fail 0
Frontend build: 成功，写入 backend/src/main/resources/static
Backend package: 退出码 0
git diff --check: 退出码 0
OpenAPI Redocly lint: 0 errors, 0 warnings
```

- Step 7 基线 187 项测试（含 review 修复）保持通过；Step 8 新增 `Step8ContractTests`（2）、`Step8FaultInjectionTests`（3）。
- `Step8ContractTests` 通过真实 MockMvc HTTP 栈核对：Cookie 属性、CSRF/Origin、401/403 错误体、管理分页 envelope、旧数组兼容、设置 snapshot/version/pending 语义、runtime 主路径与兼容别名、分页默认和上限。
- `Step8FaultInjectionTests` 覆盖目标库不可达、元数据仓库故障 fail-closed、提交后调用日志写入失败。
- 旧 `/api/insert` 数值 code/400 约束错误与新 `/api/v1/data` 409 约束错误由现有基线测试和真实 MySQL `MySqlStep8IT` 共同验证，未混用。
- 429/`Retry-After` 由 `DataSchedulingHttpTests`、`DataQueueTests` 和 `DataIntake*Tests` 验证；Cookie/CSRF 由 `AuthApiTests`、`AuthCookiesTests` 和 `Step8ContractTests` 验证。
- 最终 clean test 在性能测试清理工具的测试侧修复之后再次执行，结果仍为 192/0/0/0；最终证据见 `docs/step8-artifacts/h2/`。
- 最终后端包：`ai-ingest-gateway-0.0.1-SNAPSHOT.jar`，退出码 0；最终 Edge 浏览器验收使用该包重新执行并通过。

## 4. 真实 MySQL 端到端（HTTP）

`scripts/verify-step8-mysql.ps1` 创建随机 MySQL 元数据库，运行 `MySqlStep8IT`（9 项），执行后删除元数据库；目标 schema 由测试创建/删除。最终结果：

```text
MySqlStep8IT: Tests run: 9, Failures: 0, Errors: 0, Skipped: 0
```

覆盖：

1. 管理员首次登录/强制改密、refresh Cookie+CSRF+Origin、logout/cookie 清理。
2. 注册关闭/开启、角色注入拒绝、USER 访问管理 API 被拒。
3. H2 JDBC 驱动上传、MySQL 数据源创建、保存/未保存连接测试、真实表/列浏览。
4. Token 创建、允许操作限制、轮换后旧 Token 失效、撤销。
5. 跨表与跨 schema 授权隔离（MySQL 以 catalog 表示 schema）。
6. INSERT 单行/多行/坏行整体回滚；SELECT 类型转换、截断、空结果、超大响应完整错误；管理端 data_call_log 查询。
7. UPDATE/DELETE 多行、0 行、缺 where 拒绝、主键修改拒绝、失败操作日志。
8. InnoDB 事务和 MyISAM 显式非事务策略。
9. 旧 `/api/insert` 对象/数组/混合字段、数值错误兼容、回滚和旧 ingest_log 查询。

Step 7 的 `verify-step7-mysql.ps1`（3 项）继续覆盖设置/审计/清理/MySQL 分页 SQL。Step 4/5/6 脚本继续覆盖目标 MySQL 事务、CRUD 和锁/取消/死锁。Step 8 最终回归中重跑这些脚本，输出退出码 0：

```text
verify-mysql-migration.ps1 -WithAppStartup: RESULT=PASS（空库 5；升级 1+4；重复 0；密码保留）
verify-step4-mysql.ps1: EXIT=0
verify-step5-mysql.ps1: EXIT=0
verify-step6-mysql.ps1: EXIT=0
verify-step7-mysql.ps1: EXIT=0; RESULT=PASS; MySqlStep7IT Tests run: 3
verify-step8-mysql.ps1: EXIT=0; RESULT=PASS; MySqlStep8IT Tests run: 9
MySqlCrudIT / MySqlTableTransactionIT / MySqlConcurrencyIT: 各 Tests run: 1, Failures: 0
```

MySQL 最终报告和脚本日志保存在 `docs/step8-artifacts/mysql/`。测试结束后按前缀检查，`gateway_step8_*`/`ingest_mig_*`/`ingest_verify_*`/`gw_s8_*` 剩余 schema 数为 0。

## 5. 故障注入矩阵

层次说明：**真实 MySQL** 指真实数据库/真实网络；**受控替身** 指 Mockito/测试驱动/测试 Mapper；**H2 真实数据库** 指真实 JDBC/H2 但非 MySQL。不同层次不互相冒充。

| 场景 | 触发与预期 | 实际层次与证据 | 结果 |
|---|---|---|---|
| 目标库不可达 | 关闭端口 + Hikari 连接超时；有界失败，不无限等待 | `Step8FaultInjectionTests.unreachableTargetFailsBoundedAndRecordsSafeFailure`；真实网络连接拒绝 + 真实 Data API；<5s、5xx、调用日志 FAILED | PASS |
| 元数据库不可用 | 认证/授权查询失败必须 fail-closed，不伪报成功 | `Step8FaultInjectionTests.metadataRepositoryFailureFailsClosedForAdminAndDataRequests`；受控 UserRepository/ApiTokenRepository 故障；管理 5xx、数据 5xx、目标 0 行 | PASS（受控替身；未真实停共享元数据库） |
| 连接池耗尽 | acquire timeout、许可不提前释放、指标正确 | `DataQueueTests.connectionPoolExhaustionHoldsPermitAndQueuesSecondRequest`；H2 真实数据库 | PASS |
| 行锁等待 | 超时映射正确、取消尽力 | `DataCrudTests.lockWaitFailureMapsToTargetLockTimeout`；`MySqlConcurrencyIT` 真实 MySQL 锁等待 | PASS |
| 数据库死锁 | 正确回滚/如实报告，不自动重试写 | `MySqlConcurrencyIT` 真实 MySQL 死锁 | PASS |
| 执行中断链 | 不把未知结果声称为确定回滚 | `DataWriteTransactionTests`、`DataQueueTests`、`MySqlConcurrencyIT` | PASS |
| commit 断链 | `TARGET_RESULT_UNCERTAIN`，连接淘汰 | `DataWriteTransactionTests.commitFailureIsReportedAsUncertainResult`；单元 | PASS |
| rollback 失败 | 不恢复 autoCommit，连接淘汰 | `DataWriteTransactionTests.rollbackFailureEvictsWithoutEnablingAutoCommit`；单元 | PASS |
| 驱动不响应 cancel | HTTP 可结束但执行槽仍被任务占用 | `DataExecutionPoolTests.executionBudgetTimeoutDoesNotReleasePermitWhileWorkerStillRuns`；受控替身 | PASS |
| 提交后日志写入失败 | 业务结果不伪装成回滚，产生可定位告警 | `Step8FaultInjectionTests.callLogInsertFailureDoesNotRewriteTheCommittedResult`；H2 真实数据库 + spy，目标行保留、日志警告含 traceId | PASS |
| 输入/输出超限 | 完整错误、不泄漏资源 | `DataCrudTests.responseSizeLimitReturnsCompleteError`、`oversizedSelectReleasesPooledConnectionForNextRequest`、`BoundedJsonTests`、`DataIntake*Tests` | PASS |
| 数据源更新/停用 | 排队任务与在途事务遵守生命周期 | `DataQueueTests.disablingDataSourceCancelsQueuedTaskAndRejectsNewRequest`、`DriverAndDataSourceApiTests.dataSourceUpdateKeepsInFlightLeaseOnOldPool`、`DataSourceLifecycleRaceTests` | PASS |
| HTTP 断开/超时 | 未开始任务不执行；已开始结果需核实 | `DataQueueTests` 超时/取消、`DataIntakeReaderTests` 断链读取、`DataPlaneLifecycleTests` | PASS |
| 真实元数据库停机 | 生产 DB 进程不可用时不绕认证 | 本次未停止共享元数据库；以第 2 行受控 fail-closed 测试替代，明确标记未真实复现 | BLOCKED（未实测真实 DB 停机） |

## 6. 并发与资源稳定性

| 场景 | 证据 | 结果 |
|---|---|---|
| 全局/单源上限、公平轮转 | `DataExecutionPoolTests.globalPermitAndQueueCapacityRejectBeyondConfiguredBound`、`saturatedSourceDoesNotBlockAnotherSource` | PASS |
| 饱和源不阻塞其他源 | `DataExecutionPoolTests`；30 分钟稳定性期间同时 globalActive=5、sourceActive 1=4/2=1、queue=0 | PASS |
| 队列满/内存满/接收满/排队超时 | `DataQueueTests`、`DataIntakeAdmissionTests`、`DataBodyBudgetTests`、`DataSchedulingHttpTests` | PASS |
| 计时回调延迟仍不执行过期任务 | `DataExecutionPoolTests.dispatcherRejectsExpiredTaskEvenBeforeTimerCallbackRuns`、`drainUsesMillisecondsRatherThanTreatingThemAsNanoseconds` | PASS |
| 预算转移/失败路径只释放一次 | `DataBodyBudgetTests.transfer...`、`QueuedRequestGuardTests`、`DataExecutionPoolTests` | PASS |
| 同表不同键不被 JVM 表锁串行化 | `DataExecutionPoolTests.sameSourceTasksRunConcurrentlyWithoutJvmTableSerialization`；MySqlConcurrencyIT 真实表 | PASS |
| 同行条件 UPDATE 数据库竞争 | `MySqlConcurrencyIT`、`DataCrudTests.lockWait...` | PASS |
| 数据面满载时管理 API 可访问 | `DataQueueTests.managementApiRespondsWhileDataWorkerIsHeld`；30 分钟期间管理 runtime 查询持续返回 | PASS |
| 动态增减并发不杀在途事务 | `DataRuntimeServiceTests`、`DataExecutionPoolTests.perSourceLimitIncreaseAndDecrease...`、`dynamicGlobal...` | PASS |
| 压力结束执行/队列/内存恢复 | 30 分钟稳定性 `runtimeAfter`：globalActive=0、queueSize=0、intake/retained=0、sourceActive 全 0；连接池 idle 恢复 | PASS |
| 连接/线程/句柄/内存/GC | 30 分钟进程采样（10 秒间隔）和结束连接池；未上传驱动；线程 62–75、句柄 551–655、GC 数据见性能报告 | PASS（采样周期内未持续增长） |
| 类加载器/loaded-class 数量 | 本轮没有直接采集 classloader/loaded-class 计数；没有 JVM heap dump 或 classloader 弱引用分析 | BLOCKED（本轮未采集；不能宣称类加载器稳定） |

## 7. 性能

完整结果、命令、数据集、并发、状态计数、延迟分位、队列/执行耗时、资源采样和容量建议见 [PERFORMANCE_REPORT.md](PERFORMANCE_REPORT.md)。

- 短时探测：先做 1 分钟容量探测，再做 30 分钟稳定性测试。
- 队列满/限流探测单独执行，包含 429；没有把 429 排除后报告成功率。
- 30 分钟稳定性使用 2 个数据源（正常源和单 worker 饱和源）、管理查询、低恒定并发；目标为远程 MySQL `8.3.0`。
- 30 分钟实际结果：20,136 请求、19,965 成功、0 次 429、171 次其他错误（全部为饱和源 504）、吞吐 11.17 req/s；正常源与管理查询全部成功；队列等待 p95 1ms；结束后运行态归零。完整数据见性能报告。
- 没有已确认的生产 SLO；报告只给实测容量和建议，不宣称“性能达标”。
- **性能清理工具修复**：30 分钟运行结束后，首次 `DROP DATABASE` 因性能锁 helper 的 MySQL 会话仍持有 `PERF_LOCK` 元数据锁而 30 秒超时；人工确认并清理该测试会话后，目标 schema 已删除，随后前缀检查 `remaining=0`。失败的是测试清理步骤，不是被测应用；30 分钟结果在清理前已写入并保存。随后修改 `Step8PerfTarget`/`verify-step8-performance.ps1`：锁 helper 通过 `lock.stop` 优雅释放并关闭连接后再清理 schema，并用一次 1 分钟探测验证（602 请求、退出码 0、`PERF_LOCK_RELEASED`、剩余 schema 0）。证据见 `docs/step8-artifacts/performance/cleanup-fix-probe/`。

## 8. 停机与恢复

`scripts/verify-step8-shutdown.ps1` 启动**实际打包 jar**（JMX Admin MXBean 关闭），使用真实 MySQL 目标和行锁：

- 在途 UPDATE 请求 200，耗时约 2.5s；排队请求 503 `SERVICE_DRAINING`；停机期间新数据请求 503 `SERVICE_DRAINING`。
- 实际停止总耗时约 6 秒（含 2 秒锁释放和 4 秒排空/清理）；无毫秒/纳秒误算。
- 数据面先停准入/排空，再关闭目标池、驱动加载器、调度线程，最后 Web 服务器；见 `DataPlaneLifecycle` 和 `DataPlaneLifecycleTests`。
- `server.shutdown=graceful`、`spring.lifecycle.timeout-per-shutdown-phase` 与 `data.shutdown-drain-seconds` 的宽限期配置见 [DEPLOYMENT.md](DEPLOYMENT.md)。

强制终止后的恢复：`verify-step8-backup-restore.ps1` 用 `Stop-Process -Force` 停止应用后再恢复/启动；`verify-mysql-migration.ps1 -WithAppStartup` 在同一 schema 上停止后二次启动，验证管理员密码不重置、迁移不重复。恢复元数据/插件/Token 的证据见 [BACKUP_RESTORE.md](BACKUP_RESTORE.md)。强杀前的在途日志可能不完整，不能承诺完整审计链。

## 9. 备份、恢复与迁移

完整演练、命令、实际输出和限制见 [BACKUP_RESTORE.md](BACKUP_RESTORE.md)：

- 元数据库 15 张表/52 行/5 条 Flyway 历史一致；插件 1 个 jar 哈希一致；恢复后旧管理员密码 401、改密后密码可登录。
- 恢复后数据源密码可解密、连接测试成功、自定义驱动加载、机器 Token 可调用；无新增迁移。
- 目标业务表不在元数据备份内且未被恢复；目标业务行数保持。
- 空库 V1→V5、带旧数据 V1→V5（1+4）、重复启动无迁移、旧密码哈希保留。
- 生产 caveat：本机没有 `mysqldump`/`xtrabackup`，JDBC 工具只用于演练；生产必须使用正式一致备份、异地加密保留、密钥管理和恢复演练。`plugin_file.stored_path` 是绝对路径，恢复目录变化必须重定位/校验。

## 10. 多实例边界

`scripts/verify-step8-multi-instance.ps1` 启动两个共享 MySQL 元数据库的打包实例，实际验证：

- 每个实例的全局/单源执行许可分别生效（两实例可同时有活动请求）；数据库唯一约束跨实例生效（同用户名并发创建一名一冲突）。
- 配置缓存按实例隔离：实例 A 保存动态设置后，B 的生效值仍可能为旧值；B 持久化值已更新，但缓存不失效。这是 **不支持的多实例保证**。
- 清理互斥为每实例 `AtomicBoolean`；两个实例可同时启动清理，**不提供跨实例清理互斥**。
- 登录失败计数为每实例内存；在 A 锁定不等于 B 锁定。**不提供共享登录失败计数**。
- 最后管理员保护使用共享数据库行锁（`AdminMembershipGuard`），既有 `LastAdminConcurrencyTests` 用两个并发服务事务验证；本次未另起两个完整 app 实例重复该单点断言。
- 共享访问 Token 可在两个实例间验证（同一 JWT 密钥/共享用户库）；refresh Cookie 的数据库状态共享，但前端实例/页面边界仍不构成集群会话一致性保证。

本次实际客户端结果 JSON 完整，覆盖：跨实例 JWT=200；两实例同时 globalActive=1、sourceActive={1:1}、queue=0；配置保存后 A 生效 7/B 仍生效 10 且 B 持久化值已为 7；两实例清理均 200；同用户名并发创建 A=409/B=200；连续 5 次错误登录后 A=429/B 用正确密码=200；最后管理员仅做既有数据库行锁测试，未另起两个完整 app。

**工具退出码说明**：`verify-step8-multi-instance.ps1` 退出码为 1（`Multi-instance client failed`），但 `step8-multi-instance.mjs` 已写出完整 `multi-instance-result.json`、stderr 为空、结果与上述观测一致。这是测试包装器读取 Node 退出码的问题，不是产品行为失败；后续可把包装器改为按结果 JSON 断言，但本次没有把它计入通过的发布验收。边界结果文件保存于 `docs/step8-artifacts/multi/`。

**结论**：V1 默认推荐单实例。多实例只验证了上述边界，不能视为多实例部署验收通过；要支持生产集群必须先补齐配置失效传播、清理协调、登录失败计数共享等。**多实例相关发布项按 NOT IN SCOPE（V1 单实例）处理，边界观测结果不作为发布通过依据。**

## 11. 前端完整验收

- 扩展 `frontend/tests/step7-admin.e2e.mjs` 并新增 Step 8 入口 `scripts/verify-step8-browser.ps1`。真实 Edge 流程：
  登录/首次改密 → 驱动与数据源 → 表列浏览 → Token 创建（全部操作）→ 一次性明文 → INSERT → 轮换 → 旧 Token 401 → 新 Token INSERT/SELECT/UPDATE/DELETE → 撤销 → 旧 API Key/旧接口日志 → 设置修改/待重启/非法值错误 → 运行状态轮询/失败/离开停止 → 新旧日志/审计/清理 → 用户 → USER 首次改密后无管理权限/API 403 → 退出。
- 一次性明文：关闭对话框后清除，未进入 localStorage/URL；轮换明文同样检查。
- 数据源历史脱敏 JDBC URL 不写回；密码 KEEP/REPLACE 默认 KEEP；保存成功与连接测试成功分别提示。
- 运行页 5 秒轮询、请求不叠加、离开停止；请求失败显示错误和最后更新时间。
- 表单错误、网络错误、版本冲突由前端可解释错误处理；服务端测试覆盖 400/401/403/409/422/429/503。
- 截图位于 `docs/step8-screenshots/`（脱敏；不截取原始 Token）；脚本入口见 `scripts/verify-step8-browser.ps1`。

## 12. 交付物

- [STEP8_ACCEPTANCE.md](STEP8_ACCEPTANCE.md)（本文）
- [PERFORMANCE_REPORT.md](PERFORMANCE_REPORT.md)
- [DEPLOYMENT.md](DEPLOYMENT.md)
- [BACKUP_RESTORE.md](BACKUP_RESTORE.md)
- [RELEASE_CHECKLIST.md](RELEASE_CHECKLIST.md)
- OpenAPI（`docs/openapi.yaml`）、API contract（`docs/API_CONTRACT.md`）、实施计划、README
- `MySqlStep8IT`、`Step8ContractTests`、`Step8FaultInjectionTests`、性能/停机/多实例/备份恢复脚本及 Step 8 证据产物
- 原始证据：`docs/step8-artifacts/h2/`（最终 clean test 与 Step 8 测试报告）、`docs/step8-artifacts/mysql/`（MySQL IT 报告和 Step 4-8 日志）、`docs/step8-artifacts/performance/`（1 分钟容量/队列满探测、30 分钟稳定性、清理修复探测）、`docs/step8-artifacts/multi/`（多实例边界结果与退出码）、`docs/step8-screenshots/`（20 张浏览器截图）

## 13. 已知风险、未验证项与发布阻塞

- 真实元数据库停机的故障注入未执行（受控仓库故障已验证 fail-closed）；需在生产变更评审中补齐或接受风险。
- 多实例不是 V1 发布目标；配置传播、清理互斥、登录失败计数不共享。
- 性能没有已确认 SLO；30 分钟结果为本次隔离环境实测，不能替代生产容量评审。生产网络、表数据量、GC、磁盘和 MySQL 参数不同需重测。
- 30 分钟测试的清理阶段发现过性能锁 helper 的 MySQL 会话残留（导致 schema 删除超时）；已人工清理、修改测试工具并用 1 分钟探测验证。应用本身没有因此失败，但说明压测清理必须检查 schema 剩余数；后续运行应使用已修复脚本。
- 多实例包装器本次退出码为 1，完整结果 JSON 已生成且 stderr 为空；不是产品请求失败，但尚未修复包装器的退出码判定，不能作为“脚本通过”的门禁。
- 类加载器/loaded-class 数量未直接采样；只有线程、句柄、working set、GC 采样和“未上传驱动”的事实，不能据此宣称类加载器绝对稳定。
- 前端构建通过，但 Vite 报告主 JS chunk 大于 500 kB 的非阻断告警；V1 可用，后续可做代码分割。
- 备份使用 JDBC 同实例逻辑演练；生产工具（mysqldump/XtraBackup/云快照）、PITR、加密、异地保留未在本机实测。
- 恢复目录变化时 `plugin_file.stored_path` 绝对路径必须重定位；否则驱动不可加载。
- 强制终止可能丢失尚未落盘的调用日志/审计；不能承诺完整。
- 现有登录失败/清理/配置缓存为实例内状态；V1 推荐单实例。
- 未进入 V2：不实现应用、应用成员授权、用户自助 Token、endpoint 模板或元数据缓存。

## 14. 发布候选结论

- **单实例发布候选：具备条件，待 review。** 功能、192 项 H2、真实 MySQL、真实浏览器、故障/并发、实际打包应用停机、备份恢复和 30 分钟稳定性均已执行；没有发现单实例功能性阻塞缺陷。
- **不等于已获准上线。** 本次未推送、未部署、未操作生产数据库；上线仍需按 [DEPLOYMENT.md](DEPLOYMENT.md) 配置生产密钥、MySQL、HTTPS、持久卷、代理超时、正式备份和变更审批。
- **多实例：不支持作为 V1 发布目标**；不能把两个进程启动成功当作集群验收。该边界观测按 NOT IN SCOPE 记录，不作为发布通过依据。
- 发布前需明确接受或补齐的未通过/未验证项：真实元数据库停机注入（BLOCKED）、类加载器数量采样（BLOCKED）、生产备份工具/异地恢复、生产 SLO/容量确认、多实例包装器退出码（测试工具）。其余已知限制见 [RELEASE_CHECKLIST.md](RELEASE_CHECKLIST.md)。

## 15. 复验命令

```powershell
cd backend
.\mvnw.cmd clean test
.\mvnw.cmd -q -DskipTests package

cd ..
.\scripts\verify-mysql-migration.ps1 -ConfigPath <隔离测试配置> -WithAppStartup -AppPort 3417
.\scripts\verify-step7-mysql.ps1    -ConfigPath <隔离测试配置>
.\scripts\verify-step8-mysql.ps1    -ConfigPath <隔离测试配置>
.\scripts\verify-step4-mysql.ps1    -ConfigPath <隔离测试配置>
.\scripts\verify-step5-mysql.ps1    -ConfigPath <隔离测试配置>
.\scripts\verify-step6-mysql.ps1    -ConfigPath <隔离测试配置>

.\scripts\verify-step8-backup-restore.ps1 -ConfigPath <隔离测试配置>
.\scripts\verify-step8-shutdown.ps1      -ConfigPath <隔离测试配置>
.\scripts\verify-step8-multi-instance.ps1 -ConfigPath <隔离测试配置>
.\scripts\verify-step8-browser.ps1       -Port 3318
.\scripts\verify-step8-performance.ps1   -ConfigPath <隔离测试配置> -DurationMinutes 30 -SaturatedWorkers 1

cd frontend
pnpm build
node --test --test-concurrency=1 tests/session-race.test.mjs

cd ..
git diff --check
```

脚本均需 JDK 17；PowerShell 执行策略禁止 `.ps1` 时使用 `powershell.exe -NoProfile -ExecutionPolicy Bypass -File`。
