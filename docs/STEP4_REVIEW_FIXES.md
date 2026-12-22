# Step 4 Review 直接修复记录

## 变更

1. 提交失败、回滚失败的连接不再恢复 autoCommit=true，返回 TARGET_RESULT_UNCERTAIN 并 abort；受管连接代理在 abort 的 finally 中显式调用 Hikari evictConnection，驱动 abort 不支持也必须淘汰连接，租约只归还一次。
2. 仅在确认提交/回滚成功后恢复自动提交。回滚失败不再隐藏成普通约束失败。
3. 新旧 INSERT 链路都验证真实目标表的事务保证：H2 普通表、MySQL InnoDB 普通表；MySQL MyISAM、视图和未确认的数据库/引擎在 REQUIRE_TRANSACTION 下返回422 TRANSACTION_UNSUPPORTED。显式 ALLOW_NON_TRANSACTIONAL 仍可用于其他驱动的基础单行写入；本次未增加管理员事务保证声明字段，未修改迁移。表结构/引擎被外部并发DDL修改不在网关可保证范围内。
4. 两个入口共享 QueuedRequestGuard，启动与取消原子竞争。异步超时/错误/完成时取消未开始任务，并尝试从执行队列移除；已取消任务即使被线程取得也不会执行业务。异步总超时读取 server.async-timeout-seconds（默认50秒，重启生效）。执行已经开始时只报告超时和结果需核实，不声称数据库已停止或回滚。
5. 旧 /api/insert 的目标约束错误保持 HTTP400 和数值code400；新接口保留409。队列429和超时等新增行为仍明确返回。

## 回归验证

覆盖提交不确定、回滚失败、连接淘汰、MySQL引擎探测、两个HTTP入口排队超时后不写入、旧约束状态兼容、任务只执行一次及结束响应不启动任务。

真实MySQL验证使用 scripts/verify-step4-mysql.ps1 -ConfigPath <隔离测试库JSON>；测试创建随机 gateway_tx_review_* schema，校验InnoDB重复键全回滚、MyISAM事务模式拒绝、显式非事务单行成功和批量拒绝，最后删除本次schema。不读取/修改既有业务表，不提交凭据。

第6步继续负责单源公平调度、独立排队超时、内存预算、执行中取消、动态调整与优雅停机。本次没有实现SELECT/UPDATE/DELETE，没有推送、部署或修改Git历史。

## 本轮实际结果

- 后端完整测试：96 tests，0 failures，0 errors，0 skipped；退出码0。
- git diff --check 通过。
- 真实MySQL引擎集成测试已提供，但本轮没有可确认的隔离测试配置路径，未执行；不能以Mock或H2通过替代MySQL实测。

- 后端打包：mvnw.cmd -q -DskipTests package，PACKAGE_EXIT=0。

## Review 复核补验

- 后端完整测试复核：`96 tests, 0 failures, 0 errors, 0 skipped`；`git diff --check` 通过；打包通过。
- 使用隔离的 FineReport/RPA MySQL 测试库补跑真实 MySQL IT（随机 `gateway_tx_review_*` 临时 schema，执行后删除，不读取或修改既有业务表）。首次运行在测试准备阶段报 `No database selected`：测试在 `setCatalog` 之前创建 Statement，随后复用了该 Statement。已改为在设置 catalog 后重新创建 Statement；属于测试准备问题，不改生产 SQL 路径。
- 复跑 `scripts/verify-step4-mysql.ps1 -ConfigPath <隔离测试库JSON>` 结果：`MySqlTableTransactionIT` Tests run 1, Failures 0, Errors 0。真实 InnoDB 重复键事务全回滚、MyISAM 在 REQUIRE_TRANSACTION 下拒绝、显式非事务单行成功、非事务多行拒绝均通过。
