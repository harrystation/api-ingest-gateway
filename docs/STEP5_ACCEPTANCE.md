# Step 5 完整基础 CRUD 交付记录

日期：2026-12-22

- Step 4 review 修复收录 commit：`24d6aef fix(step4): harden transaction and async cancellation handling`
- Step 5 实现 commit：`2db2574 feat(step5): implement shared JSON CRUD data path`
- Step 5 交付记录 commit：`4c7103d docs(step5): record CRUD acceptance and verification`
- P1 查询大小保护修复见 [STEP5_REVIEW_FIXES.md](STEP5_REVIEW_FIXES.md)；未改写历史。

范围：复用现有 `POST /api/v1/data`、JSON 输入插件、机器 Token 认证、物理表解析/授权、有界执行池、`DeferredResult` 和异步取消保护，实现 SELECT/UPDATE/DELETE 基础 CRUD；不是第 6 步完整并发控制，也没有提前实现分页、排序、聚合、JOIN、复杂 DSL 或字段级权限。

## 1. 完成内容

### 共享入口与执行链

- INSERT/SELECT/UPDATE/DELETE 共用同一个 `DataController`、请求准入、Token 重查、物理表解析/授权、连接获取、工作线程和异步取消保护；没有为每种操作建立独立执行链。
- 所有操作都经过真实 JDBC 元数据解析后生成 SQL；表名、投影列、更新列和条件列都来自同一个已解析物理对象。
- 条件值和更新值全部使用 `PreparedStatement` 占位绑定。
- 操作、返回行数、影响行数、可靠性、事务标记、耗时和错误继续写入 `data_call_log`。

### WHERE

- 仅支持 AND 数组和 `eq`、`in`、`isNull`、`isNotNull`。
- 严格拒绝字符串 where、嵌套/未知字段、未知操作符、未知列、列类型不兼容和非法值组合。
- 最多 20 个条件，单个 `in` 最多 100 个值，WHERE 绑定参数最多 500。
- `UPDATE`/`DELETE` 缺失或空 where 返回 400 `WHERE_REQUIRED`；`SELECT` 可省略或传空数组。

### SELECT

- 必须显式提供非空 `columns`；拒绝 `*`、函数/表达式、未知列和重复列。
- 默认 `limit=100`，最大 `1000`；读取 `limit+1` 行判断 `truncated`，仅返回 `limit` 行。
- 不提供 offset/page/sort/count/聚合/JOIN；返回顺序不保证。
- 结果按真实 JDBC 类型显式转换：BIGINT 和 DECIMAL/NUMERIC 返回字符串；日期时间返回 ISO 字符串；二进制、LOB 和复杂类型返回 422 `TYPE_UNSUPPORTED`。
- 文本列通过字符流分块读取，不调用完整 `getString()`；行和最终统一响应均采用带上限的计数输出，不再先生成任意大小的字节数组。超过 `data.select.max-response-bytes` 时立即中止并返回完整 422 `RESPONSE_TOO_LARGE` JSON 错误，不输出半截 JSON。
- 应用限额只约束网关实际读取/保留/序列化的内容；JDBC 驱动仍可能预取或缓冲结果，驱动内部内存不能由应用预算保证。
- SELECT 不调用目标表事务保证检查；requiring transaction 的普通表和视图均可读取。

### UPDATE / DELETE

- `UPDATE` 需要非空 `values` 和非空 `where`；拒绝未知列、生成列、真实主键列和重复列。
- `DELETE` 需要非空 `where`；物理删除；条件可匹配多行；0 行受影响仍返回 200。
- 更新值和条件值复用现有严格类型转换，显式 null 允许并按数据库约束处理。
- 事务模式使用既有本地事务与提交/回滚/连接淘汰逻辑；非事务模式允许一次条件 `UPDATE`/`DELETE`，不会按影响行数误判为多行 INSERT，并标记 `transactional:false`。
- 更新/删除失败继续保留提交不确定、回滚失败、约束、锁等待等安全映射，不自动重试。

### 测试与文档

- 增加 H2 CRUD 集成测试、Queue 任务中 UPDATE 的权限撤销/修改/超时取消测试、SELECT 有界读取/计数输出测试、MySQL opt-in CRUD 集成测试和脚本 `scripts/verify-step5-mysql.ps1`。
- 更新 `docs/openapi.yaml`、`docs/API_CONTRACT.md`、`docs/IMPLEMENTATION_PLAN.md`、`README.md`。
- 本步未新增或修改 Flyway 迁移；未推送、未部署。

## 2. 实际验证

### H2 全量后端测试

```powershell
cd backend
.\mvnw.cmd -q clean test
```

实际结果：

```text
TOTAL tests=122 failures=0 errors=0 skipped=0
```

覆盖内容包括：既有 Step 1-4 与 review 修复测试；CRUD 正常路径、空结果、0 行变更、缺失/空 where、字段/列类型/参数上限、非法 SQL 片段、跨表/跨 schema 越权、SELECT 截断、结果类型、选中文本有界读取、中文/转义字符实际 JSON 字节、多个正常行累计超限、最终响应预算、连接/结果集/reader 释放、唯一约束回滚、外键删除约束、H2 锁等待、非事务多行更新/删除、视图 SELECT、主键/生成列拒绝、显式 null，以及排队后撤销/修改/超时保护。

### 真实 MySQL

使用隔离的 MySQL 测试配置；脚本只创建随机 `gateway_tx_review_*` / `gateway_crud_review_*` 临时 schema，验证后删除，不读取或修改既有业务表，不提交凭据。

```powershell
.\scripts\verify-step4-mysql.ps1 -ConfigPath <隔离测试配置>
.\scripts\verify-step5-mysql.ps1 -ConfigPath <隔离测试配置>
```

实际结果：

```text
MySqlTableTransactionIT: Tests run: 1, Failures: 0, Errors: 0, Skipped: 0
MySqlCrudIT:             Tests run: 1, Failures: 0, Errors: 0, Skipped: 0
```

- Step 4 MySQL IT 覆盖 InnoDB 重复键事务全回滚、MyISAM 在 `REQUIRE_TRANSACTION` 下拒绝、显式非事务单行成功和非事务多行拒绝。
- Step 5 MySQL IT 通过 Spring/MockMvc 的完整控制器、Token、执行池、物理表解析和异步工作链连接真实 MySQL，覆盖 SELECT 类型转换、UPDATE、DELETE、主键不可修改、InnoDB 唯一约束回滚，以及 MyISAM 显式非事务多行 UPDATE/DELETE。

### 打包与静态检查

```text
.\mvnw.cmd -q -DskipTests package
PACKAGE_EXIT=0

git diff --check
DIFF_CHECK_EXIT=0

SnakeYAML OpenAPI parse/reference check
YAML_OK
REFS=164 MISSING=0
```

## 3. 未完成项 / 边界

- 第 6 步仍负责公平调度、独立排队超时、接收/排队内存预算、执行中取消、动态调整和优雅停机；本步只沿用已有简单队列容量拒绝和异步未开始任务取消。
- 不提供 offset/page/sort/count/聚合/JOIN/复杂 where DSL；不提供字段/行级资源权限、幂等平台或自动重试写入。
- 元数据仍按请求读取真实 JDBC 元数据，未接入缓存。
- 真实 MySQL 验证覆盖 CRUD 主路径和事务策略；完整故障注入、连接池耗尽、锁等待和并发压测仍在第 8 步。
- 管理端尚未提供 CRUD 执行页面或第 7 步完整日志查询/清理页面。
- endpoint 模板、登录失败计数跨实例治理等既有未完成项保持原计划。

## 4. 复验方法

1. 在 `backend` 执行 `.\mvnw.cmd -q clean test`，确认 H2 全量 122 项通过。
2. 用隔离测试配置执行 `.\scripts\verify-step4-mysql.ps1 -ConfigPath <隔离配置>` 和 `.\scripts\verify-step5-mysql.ps1 -ConfigPath <隔离配置>`，确认两项 MySQL IT 结果均为 1/0/0/0。
3. 执行 `.\mvnw.cmd -q -DskipTests package`。
4. 检查 `git diff --check` 及 OpenAPI YAML/ref 校验。
5. 真实 MySQL 脚本的临时 schema 应全部被删除；任何失败都不得改用生产库复验。
