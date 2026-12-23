> V1.2.0 已完成本轮复验；当前结果以 [V1_2_STEP6_ACCEPTANCE.md](V1_2_STEP6_ACCEPTANCE.md) 和 [V1_2_DEPLOYMENT.md](V1_2_DEPLOYMENT.md) 为准。下文 Step8 数字为历史结果。

# Step 8 性能与稳定性实测

日期：2026-12-22
被测版本：Step 8 验收版本（基线 `c2123c3`，schema V5）
**本报告只给实测容量和建议配置，不宣称达到任何未经业务方确认的 SLO。**

## 1. 环境、数据集与负载口径

- 应用：实际打包 jar，`java -jar`，JDK `17.0.21.1`；未设置显式 `-Xmx`，使用 JVM 默认 ergonomics。
- 元数据库：隔离 MySQL `8.3.0`；目标库：同一隔离 MySQL 实例，网络为局域网远程 JDBC。
- 目标表：`PERF_ITEMS`（InnoDB，主键 `ID`，唯一索引 `CODE`，普通索引 `CREATED_AT`，初始 2,000 行）；`PERF_LOCK`（InnoDB，1 行，用于制造一个饱和数据源）。
- 数据源：正常源 `maxConcurrency=5/poolMax=5`；饱和源 `maxConcurrency=1/poolMax=1`。
- 测试调优：队列容量 `2`、排队超时 `1s`、重试间隔 `1s`、全局并发 `10`、语句超时 `10s`、执行预算 `15s`、停机排空 `30s`。这些是为在短时间暴露排队/限流行为而设置，**不是生产推荐值**。
- 客户端：Node `v24.21.0`，`fetch`，每个数据请求 60 秒客户端超时；持续期间固定并发。
- 状态统计：每个请求都计入 requested/success/429/other；**429 没有从成功率中排除**。下面分别呈现“容量/稳定性负载”和“故意队列满的饱和探测”。
- 原始结果：`target/step8-performance/` 下的 `client-result.json`、`log-stats.json`、`process-samples.csv`、`runtime-samples.csv`；验收提交前复制到 `docs/step8-artifacts/`。

## 2. 短时容量探测

### 2.1 正常容量探测（1 分钟）

并发：正常源 1 个 insert + 1 个 select + 1 个 update + 1 个 delete worker，饱和源 1 个 worker，管理查询 1 个 worker。

| 指标 | 实际值 |
|---|---|
| 总请求 | 610 |
| 成功 200 | 604 |
| 预期 429 | 0 |
| 其他错误（饱和源 504） | 6 |
| 实测吞吐 | 9.52 req/s |
| 正常源成功延迟 p50/p95/p99 | insert 455/677/703ms；select 391/542/606ms；update 446/565/608ms；delete 485/622/758ms |
| 管理 runtime（饱和期间） | 57 请求全部 200；p95 119ms |
| 饱和源 | 单 worker 持满单源许可；6 次执行超时 504，0 次成功；未影响正常源请求 |
| 运行后状态 | 运行态 globalActive/queue 归零；目标调用日志 `SUCCESS` 547、`FAILED` 6 |

结论：这是一次短时容量探测，不是最大吞吐结论；该环境下 4 个正常 worker 的实测约 9.5 req/s，延迟主要来自远程 MySQL 往返和每条请求的可配置处理。

### 2.2 故意队列满/饱和探测（1 分钟）

并发：10 个饱和源 worker + 4 个正常源 worker + 1 个管理查询；刻意使用队列容量 2。

| 指标 | 实际值 |
|---|---|
| 总请求 | 16,546 |
| 成功 200 | 90 |
| **预期 429** | **16,450** |
| 其他错误（504） | 6 |
| 实测请求速率 | 260.6 req/s |
| 全量延迟 p50/p95/p99 | 30.7 / 60.3 / 208.1ms |
| 饱和源 429 | 12,584 |
| 正常源请求也出现的 429 | 约 3,866 |

该探测明确显示：在全局队列容量很小时，饱和源会把共享队列压满，正常源也会收到 429。这不是“正常容量”，而是队列满/限流的压力证据；不能把该比例当作系统成功率，也不能把“429 去掉后的成功率”当容量。队列容量、源上限和生产负载需按业务 SLO 重新配置；V1 默认配置是队列 100、排队超时 30 秒。

## 3. 30 分钟稳定性测试

运行参数：`verify-step8-performance.ps1 -DurationMinutes 30 -SaturatedWorkers 1`。
负载：4 个正常源 worker（insert/select/update/delete 各 1）、1 个饱和源 worker、1 个管理查询 worker；`runtime` 管理查询和运行指标采样同时进行。30 分钟内没有重启、没有新增驱动上传/类加载器，也没有修改并发。

> 详细结果在本次 30 分钟运行结束后由 `docs/step8-artifacts/performance/stability-30min/` 中的 `client-result.json`、`log-stats.json`、进程/运行态采样记录；本节只引用该次运行的最终结果，不把短时探测外推为 30 分钟结论。

> **清理步骤缺陷与修复**：30 分钟运行结束后的首次 schema 删除超时，直接原因是性能锁 helper 进程被强制终止后其 MySQL 会话仍持有 `PERF_LOCK` 元数据锁；人工查到并清理该测试会话后 schema 已删除，随后接口前缀检查剩余 0。测试结果在清理前已写入并保存。随后给 `Step8PerfTarget hold-lock` 增加 `stopFile` 优雅释放、性能脚本改为写入 `lock.stop` 并等待 helper 退出再删 schema，并用 1 分钟探测验证（退出码 0、`PERF_LOCK_RELEASED`、剩余 schema 0）。这是测试工具问题，不是被测应用失败；后续复验应使用已修复脚本。

| 指标 | 实际值 |
|---|---|
| 实际运行时长 | 1,802.6 秒（30 分 2.6 秒） |
| 总请求 | 20,136 |
| 成功 200 | 19,965（数据 18,291 + 管理 1,674） |
| **预期 429** | **0** |
| 其他错误 | 171（全部为饱和源 504，0 成功） |
| 实测吞吐 | 11.17 req/s |
| 全量延迟 p50/p95/p99/max | 332.6 / 588.1 / 1,008.0 / 11,565.98ms |
| 饱和源 | 171 次全部 504；0 次成功；p50 10,476.8ms |
| 正常源 | insert 4,441、select 4,976、update 4,447、delete 4,427；全部 200 |
| 管理 runtime | 1,674 次全部 200；p95 201.8ms、p99 313.6ms |
| 正常源成功延迟 p95 | insert 589.4ms、select 546.6ms、update 587.1ms、delete 588.8ms |
| Java 执行统计 | 18,462 次执行：18,291 SUCCESS + 171 FAILED；队列等待 p95 1ms、max 139ms；执行 p50/p95/p99/max = 294 / 539 / 1,021 / 11,529ms |
| 运行后状态 | globalActive=0、queue=0、queueBytes=0、intakeActive=0、retainedBodyBytes=0、sourceActive 全 0，未发生队列满/排队超时/取消 |

该 30 分钟运行没有 429 是因为测试负载只让**一个源持满单 worker**，正常源 4 个 worker 仍可完成请求；171 个 504 是饱和源在目标行锁上超过 10 秒语句超时，**没有被当作成功或从成功率中剔除**。整个运行期间没有重启、没有新增驱动上传，也没有调整并发。

本次采样到的资源（10 秒间隔；并非每一秒都有采样）：

| 指标 | 最后采样（约 30 分钟） |
|---|---|
| 应用 CPU 时间 | 186.66 秒（约 10.4% 单核，30 分钟累计） |
| working set | 约 285 MiB（起始约 231 MiB，结束 285 MiB） |
| 线程 | 71（采样区间 62–75） |
| 句柄 | 655（采样区间 551–655） |
| Young GC | 2,151 次，累计 3.034 秒 |
| Full GC | 0 次 |
| 并发 GC | 18 次，累计 0.043 秒 |
| 总 GC 时间 | 3.077 秒 |
| 连接池（运行末采样） | 正常源 active 2 / total 4（poolMax 5）；饱和源 active 1 / total 1（poolMax 1） |

## 4. 资源与恢复

- 进程样本：`process-samples.csv`（10 秒间隔，CPU、working set、thread count、handle count、`jstat -gc`）；下表是 30 分钟运行的实际采样。
- 连接池：运行中采样显示正常源 active/total 和饱和源 active/total 均受 `poolMax`/`maxConcurrency` 限制，管理查询未被目标源饱和阻塞。
- 预算：运行中 `queueSize`、`queueBytes`、`intakeActive`、`retainedBodyBytes` 均未被用于替代真实计数；30 分钟结束后的 `runtimeAfter` 已回到 0。
- 结束状态：正常/饱和源 active 归零、queue 归零、intake/retained 归零、无剩余排队/在途；连接池回到预留容量。
- **未直接采集** JVM loaded-class/classloader 数量，也没有做 30 分钟 heap dump 或 classloader 弱引用剖析；运行期间没有上传驱动或触发新的驱动加载路径。线程、句柄、working set 和 GC 在本轮采样区间内没有显示持续单调增长，但不能据此宣称“绝对无泄漏”。

## 5. 容量结论与建议

- 在该隔离环境、2,000 行 InnoDB 目标表、远程 MySQL 和 4 个正常 worker 下，短时容量探测约 9.5 req/s；这条数字不是生产容量承诺。
- 正常源的单源上限 5、连接池 5 是并发资源上限，不是业务吞吐 SLO；增加到更多 worker 前必须同时评估全局 10、目标池、MySQL 延迟、队列、HTTP 请求超时和管理线程。
- 队列容量 2/超时 1 秒只用于暴露极限行为；生产默认 100/30 秒也应在目标环境用实际数据量复测。**不要把本项目测试配置直接用于生产。**
- 30 分钟稳定性结果见第 3 节；生产上线前应按业务峰值和目标表规模再次做一个等时长、等并发的预发测试，并按确认后的 SLO 决定配置。
- 429 是合同内的预期拒绝，不作为成功；本报告所有吞吐/成功率均同时列出成功、429 和其他错误。

## 6. 未覆盖/限制

- 没有生产目标的真实网络、生产数据量、磁盘 I/O、备份流量、其他业务并跑或 MySQL 参数调优数据。
- 只有一次 30 分钟稳定性运行；没有跨日/长时间 soak、故障恢复期间的性能或大规模并发锁竞争性能。
- 没有确认的业务 SLO，因此没有“达标/不达标”的二元结论；发布决定见 [RELEASE_CHECKLIST.md](RELEASE_CHECKLIST.md)。
