# 发布前检查与回退边界（Step 8）

基准版本：Step 7 review 修复 `c2123c3`（schema V5）。
Step 8 验收版本：包含本文件的 Step 8 提交；没有新增数据库迁移或业务接口。
结论：**具备单实例发布候选条件（待 review，不等于已获准上线）**。多实例不作为 V1 发布目标。

## 1. 发布前硬性检查

| 检查项 | 结果 | 证据 |
|---|---|---|
| Step 7 review 修复已收录且未改写历史 | PASS | `c2123c3`；`docs/STEP7_REVIEW_FIXES.md` |
| 当前验收 commit 与工具版本已记录 | PASS | 见 [STEP8_ACCEPTANCE.md](STEP8_ACCEPTANCE.md) 第 1 节 |
| 工作树干净、无未提交变更 | PASS | `git status` 为空 |
| 后端 clean test | PASS | 最终全量 192 tests / 0 failures / 0 errors / 0 skipped |
| 前端 session race 与构建 | PASS | `pnpm build`；7 pass |
| 后端打包 | PASS | `mvnw -q -DskipTests package`，退出码 0 |
| OpenAPI 校验、operationId、内部引用 | PASS | Redocly 0 错误、0 警告；`docs/openapi.yaml` |
| `git diff --check` | PASS | 退出码 0 |
| 真实 MySQL 迁移 V1→V5 / 旧数据升级 / 重复启动 | PASS | 备份恢复文档第 4.2 节；空库 5 迁移，升级 1+4 |
| MySQL Step 7/8 HTTP 端到端 | PASS | `MySqlStep7IT` 3 项、`MySqlStep8IT` 9 项 |
| MySQL Step 4/5/6 真实验证 | PASS | 三个脚本退出码 0 |
| 真实 Edge 浏览器完整流程 | PASS | `verify-step8-browser.ps1`；脱敏截图 |
| 元数据/插件目录备份恢复演练 | PASS | [BACKUP_RESTORE.md](BACKUP_RESTORE.md) |
| 真实打包应用优雅停机 | PASS | 实际 JMX 关闭、在途 200、排队/新请求 `SERVICE_DRAINING` |
| 30 分钟性能稳定性运行 | PASS | [PERFORMANCE_REPORT.md](PERFORMANCE_REPORT.md) |
| 故障注入矩阵 | PASS（有受控层次说明） | 见验收记录第五节，未验证项已单列 |
| 多实例边界 | NOT IN SCOPE（V1 单实例）；边界结果已记录；包装器退出码 1 未修复 | 见验收记录第十节；不作为发布通过依据 |

## 2. 发布环境清单

- JDK 17；本次验收 `17.0.21.1`。
- 元数据库 MySQL 8.x；本次验收 `8.3.0`。生产用独立 schema、专用账号，不使用 root。
- `APP_CRYPTO_KEY`、`APP_JWT_SECRET`、数据库密码来自部署密钥管理；不使用 `application.properties` 的开发默认值。
- `APP_COOKIE_SECURE=true`；HTTPS 反向代理；`APP_ALLOWED_ORIGINS` 与公开 Origin 完全一致。
- `APP_STORAGE_ROOT` 为持久卷，`plugins/jdbc` 可写并与元数据库成对备份。
- `SERVER_PORT` 默认 `3316`；若变更，同步修改健康检查、反向代理和 Origin。
- `APP_SHUTDOWN_TIMEOUT` 必须大于 `data.shutdown-drain-seconds` 加清理余量；容器终止宽限期必须大于该停机生命周期超时。
- 首次启动后确认管理员已改密；确认注册开关按业务要求设置。
- 首次启动前检查元数据库现状：若不是 V5 或旧版本，先备份并按迁移方案处理。

## 3. 数据与备份

- 升级/首次发布前备份：元数据库 schema + `APP_STORAGE_ROOT`（至少 `plugins/jdbc`）；保存恢复点标识。
- 记录 `flyway_schema_history` 当前版本；确认目标版本 V5。
- 验证恢复流程至少一次（本次演练使用 `verify-step8-backup-restore.ps1`；生产应使用 `mysqldump`/XtraBackup/托管快照，见 BACKUP_RESTORE 的生产 caveat）。
- `APP_CRYPTO_KEY` 独立备份在密钥管理；**恢复同一份密钥**，否则数据源密码不可解密。`APP_JWT_SECRET` 同理用于保持现有管理会话/令牌验证。
- 插件 `plugin_file.stored_path` 是绝对路径；恢复目录变化时必须用受控方式重定位或恢复原绝对路径，并校验文件 SHA-256。
- 目标业务库不在网关元数据备份恢复范围；目标库由各业务库运维方独立备份。
- 本次没有验证跨实例恢复、异地备份、binlog/PITR、备份加密或持续写入快照；生产需补齐。

## 4. 上线前冒烟

1. `GET /api/auth/public-config` 返回 200。
2. 非 HTTPS/错误 Origin 被拒绝；HTTPS 下 refresh cookie 为 Secure。
3. 管理员登录/首次改密/刷新页面恢复会话/退出。
4. 注册关闭与开启开关、USER 无法访问管理 API。
5. 上传一个测试 JDBC 驱动、创建测试数据源、测试连接、表/列浏览。
6. 创建测试 Token，轮换后旧 Token 401，撤销后不能调用。
7. 执行有界 INSERT/SELECT，确认 `data_call_log` 写入；旧 `/api/insert` 保持数值 code。
8. 设置中心修改动态值和重启生效值，确认“当前生效/待重启”；检查审计记录脱敏。
9. 手工清理记录、审计日志、运行状态页面正常；清理不触碰目标业务库。
10. 观察运行状态：全局/单源执行、队列、retained 内存、连接池；结束后归零。
11. 停止测试实例：在途请求完成，排队/新请求收到终态，停止时间符合预算；重启后数据与 Token 状态保留。

## 5. 回退边界

- **Step 8 → `c2123c3`**：没有 schema 变更，可直接回退应用包；仍建议先备份。本次验收的 Step 8 版本与基线共享 schema V5。
- **V5 → 更早 Step 6（V2）/Step 7 首版（V3）**：不能只替换 jar；必须恢复对应版本的元数据库备份，并恢复匹配的插件目录/密钥。
- **没有已验证的自动 down migration**；不运行时 `flyway undo`，不以手工 DROP/删列作为常规回退。
- 回退前确认目标业务库未受影响（网关从未拥有目标库 DDL/清理权限）。

## 6. 已知限制与发布风险

1. **单实例是 V1 推荐模式**。多实例：
   - 配置缓存按实例隔离，实例 A 保存动态设置不会立即失效实例 B 的缓存；
   - 清理互斥、登录失败计数按实例隔离；
   - 最后管理员保护使用共享数据库行锁；数据库唯一约束/事务跨实例有效；
   - 不能把“两个进程启动成功”当作多实例部署验收通过。
2. **元数据库不可用**：本次用受控仓库故障验证 fail-closed（管理请求 500、数据请求不绕过 Token 授权、目标不写入），没有实际停掉共享 MySQL 元数据库。生产仍需配合数据库高可用与故障演练。
3. **强制终止**：运行中强杀可能丢失强杀前尚未落盘的调用日志/审计；元数据库、配置、管理员密码、Token、驱动目录保留。不能承诺强杀前每次执行都有完整日志。
4. **性能无已确认 SLO**：30 分钟稳定性结果是实测容量，不是“达到承诺”。生产配额应按 [PERFORMANCE_REPORT.md](PERFORMANCE_REPORT.md) 的重测和业务 SLO 确定。
5. **数据库/驱动**：没有实现元数据缓存、endpoint 模板或集群缓存失效；驱动目录重启生效；插件路径绝对路径依赖。
6. **备份**：本机没有 `mysqldump`/`xtrabackup`，生产备份方案未在本机实测；本次只验证同实例逻辑恢复演练。
7. **应用/成员授权、自助 Token** 属于 V2，不在本次发布范围。
8. **故障注入层次**：单元/受控替身、H2 真实数据库、真实 MySQL 分别标注，不能相互冒充；详见 [STEP8_ACCEPTANCE.md](STEP8_ACCEPTANCE.md) 第五节。
9. **性能清理工具**：30 分钟测试的首次清理因锁 helper 的 MySQL 会话残留而超时；已人工清理、修复测试工具（优雅释放锁）并用 1 分钟探测验证。该缺陷不属于被测应用，但后续压测必须检查 schema 剩余数。
10. **类加载器/loaded-class 数量**：本轮没有直接采样，属于 BLOCKED 的验证项；只有线程/句柄/内存/GC 采样与未上传驱动的证据。
11. **多实例包装器**：`verify-step8-multi-instance.ps1` 退出码 1（完整结果 JSON 已生成、stderr 为空）；不是产品请求失败，但未修复包装器，不计为测试脚本通过。
12. **前端构建**：Vite 主 JS chunk > 500 kB 有非阻断告警；不影响本次功能验收。

## 7. Go/No-Go

- **单实例发布候选：可以进入上线审批/评审**，理由：功能回归、真实 MySQL HTTP 端到端、真实浏览器、优雅停机、备份恢复、故障/并发和 30 分钟稳定性均已在本机隔离环境实际执行；没有发现新的生产阻塞缺陷。
- **尚未获准上线**：本次只提交代码与验收记录，未推送、未部署、未操作生产数据库。生产上线仍需运维按 [DEPLOYMENT.md](DEPLOYMENT.md) 配置密钥、HTTPS、MySQL 账号、持久卷、代理超时和正式备份系统，并由负责人完成变更审批。
- **不推荐多实例发布**；如未来需要集群，必须先补齐跨实例配置失效传播、清理协调、登录失败计数共享和相应的发布验收。
- **阻塞项**：无已证实的单实例功能性阻塞；未通过/未验证项（真实元数据库停机、类加载器数量采样、生产备份工具、跨实例恢复、SLO 确认）和多实例包装器测试缺陷必须在生产变更评审中明确接受或补齐，不能默认为已通过。
