# V1.2.0 最终验收

日期：2026-12-23。开发基线 b5345b0；版本 1.2.0，schema V8。当前文件随正式发布提交；实际服务器切换结果见 V1_2_DEPLOYMENT.md。

## 结果

单实例发布验收通过。二进制冻结后未再更改生产代码：
- ai-ingest-gateway-1.2.0.jar：31,517,885 bytes。
- SHA-256：4A4527BD0B4DBD29343E2EDCBD529C129FB64338E379E86E9E2A447228FC11BF。
- 嵌入前端：index-BLH_K3bw.js / index-CtrJXR1J.css（实际 CSS 文件名以 static/index.html 为准）。
- 旧 3316 本机预览未停止。服务器升级由用户本轮明确授权，在全部最终验收后执行，不再停在前一轮“待 review”阶段。

## 本轮修复与工具调整

框架 404/405/415/参数类型错误原先可能落入 500；现保留 HTTP 状态及 Allow 等框架响应头，使用固定脱敏消息，不回显路径、参数或底层异常。新增六项回归，未知服务异常仍为 500。旧 /api/insert 专用数值合同不变。

版本与 OpenAPI 同步 1.2.0；历史 V1～V6 对照 v1.1.0 未修改，V7/V8 保持原文件。验收脚本从 pom 获取版本并支持 GATEWAY_VERIFY_JAR 指定冻结包。旧浏览器脚本改为 V1.2 USER 路由与带数量批删文案；保留 ADMIN 断言。

长期负载扩展为真实 USER A/B 授权 Token、同表 CRUD、table-info 样本、管理查询和一个持锁源。统计工具按秒对齐 TIMESTAMP 窗口，并新增“调用日志数=执行数”断言；不涉及生产代码或迁移变更。

## 验证清单

| 项目 | 实际结果 |
|---|---|
| 后端完整回归 | 302 tests，0 failures/errors/skipped（含新增六项） |
| 前端测试/构建 | 26 tests 通过；pnpm build 通过；保留单 chunk >500 kB 非阻断警告 |
| OpenAPI | Redocly 1.34.5 lint 通过，0 errors/warnings；56 paths、73 唯一 operationId |
| 真实 MySQL | v12 Step2/3/4，旧 Step4/5/6/7/8，多账号和认证竞态脚本全部通过 |
| 授权竞态补充 | Step3 额外执行 UserTokenConcurrencyTests 11、删除竞争 1、授权审计 1，使用真实 MySQL 元数据库 |
| 浏览器 | 冻结 JAR 的旧管理 UI、ADMIN/A/B、新版权限、Token、真实响应延迟全部通过 |
| Linux/MySQL 8.4.13 | 隔离新 schema 执行 V1→V8；两个 USER、16 个并发写入、CRUD、10 行样本、404/403/撤权401通过；临时库/用户删除 |
| 备份恢复 | 18 表/55 行/8 迁移；表及文件哈希一致；原密码、驱动解密/连接、Token、目标库隔离通过；重复启动无新迁移；remaining=0 |
| 优雅停机 | 5.76 秒；在途200，排队/新请求503 SERVICE_DRAINING |
| 示例 | Python 与 Java 各105行、100+5两批；table-info样本各10行；临时Token正确撤销 |
| 发布扫描 | 未发现真实测试库密码或私钥进入跟踪文件；冻结源码/包指纹核对通过 |

实际 MySQL 套件项数、脱敏原始数据和构建指纹见 v1.2-artifacts/verification-summary.json。测试使用随机隔离库，不把生产库作为压测目标。

## 30 分钟稳定性

冻结最终 JAR，2026-12-23 09:53:25Z～10:23:29Z，实际1804.43秒：
- 总请求23,213；成功23,039；429为0；其余174全部为故意持锁源的504，未从失败分母剔除。
- 吞吐12.86 req/s。正常 INSERT 4,819、SELECT 5,495、UPDATE 4,868、DELETE 4,812、table-info 1,329、管理查询1,716，全部成功。
- 管理查询p95约74.8ms；正常 CRUD p95约486～570ms；table-info p95约575.5ms。
- 结束时 intake/global/source active、queueSize/queueBytes、intakeBytes、retainedBodyBytes 均0，executedCount=21,497。
- 所有计数和延迟包含真实错误，不宣称该本机结果是生产SLO或极限容量。

初版统计按含毫秒 since 过滤秒精度 created_at，使日志窗口计数21,496，比执行计数少1；该旧统计原样保存在 log-stats.json，不能用作逐笔日志完整性证明。修正测试窗口后，用同一最终 JAR 跑独立1分钟：809请求，其中751数据执行；日志751条，与 executedCount 精确一致。该工具修复不改变最终 JAR。短测证据见 log-reconcile-*.json。

## 55 项矩阵映射

本表引用 V1_2_AUTHORIZATION_ACCEPTANCE_PLAN.md 的编号，按主要测试层次覆盖；不声称每一条都复制了三种测试层。

| 编号 | 证据入口 |
|---|---|
| 1–4、13、17–18、23、28、40、50–55 | DataSourceCapabilityApiTests / DataSourceGrantApiTests / DataSourceGrantConcurrencyTests / DataSourceGrantAuditTests / DataSourceGrantDeletionRaceTests；MySqlGrantIT；迁移验证 |
| 5–10、12、19、21–22、24–27、29–32、48–49 | UserTokenApiTests / UserTokenConcurrencyTests / UserTokenMigrationTests；MySqlUserTokenIT；两套浏览器；Linux A/B |
| 11、14、33–39、41–47 | Step4RuntimeAuthorizationTests / Step4QueueRecheckTests / TableInfoApiTests / ReferenceDdlProviderTests / Step4LegacyCapabilityTests；MySqlStep4IT；长期负载 |
| 15–16、20、38、46 | H2迁移测试；V8真实MySQL迁移验证（V1/V6/V7升级、重复启动、密码/历史Token保留）；旧接口基线；MySqlStep8IT |
| 运行资源/锁/事务/旧页面 | MySqlConcurrencyIT / MySqlTableTransactionIT / MySqlCrudIT / MySqlStep7IT / MySqlStep8IT / MultiAccountMysqlIT / AuthRefreshRaceTests；备份、停机和两套浏览器 |

## 已知边界与未做项

- 单实例；不提供集群限流、分布式清理互斥、共享登录失败计数。
- JDBC cancel/abort 尽力而为；不确定写不自动重试。权限检查在准入/worker时点，不承诺强行回滚已经开始的事务。
- 参考 DDL 不保证完整复建所有关联对象；原生 MySQL与元数据回退路径已测，不代表认证所有厂商驱动。
- 未对真实生产元数据库做停机故障注入；fail-closed 在受控仓库故障和测试库环境验证。未采样类加载器数量。
- 生产HTTPS/PITR/异地灾备未在本轮构建环境验收；现有内网HTTP配置保留，不宣称外网HTTPS已上线。
- 302项目后端全量为最终生产代码；此后只改测试统计工具、文档和发布证据，未改变冻结 JAR。