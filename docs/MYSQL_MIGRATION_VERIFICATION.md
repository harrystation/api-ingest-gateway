# 真实 MySQL 迁移验证（Step 2 补充）

日期：2026-12-22  
结果：**PASS**  
环境：隔离的 MySQL 测试实例，数据库版本 `8.3.0`；连接用户 `root@%`；凭据从本地连接配置读取后通过环境变量注入，未写入脚本、命令参数、日志或 Git。

## 验证方式

- 每次验证创建两个随机命名的临时 schema（`ingest_mig_empty_*`、`ingest_mig_upgrade_*`），完成后在 `finally` 中删除。
- 使用真实 MySQL Connector/J 和 Flyway，迁移脚本来自 `backend/src/main/resources/db/migration`。
- 不连接生产库，不读写 FineReport 业务库中的已有表，也不修改用户现有 schema。

## 场景与断言

### 1. 空库迁移

- Flyway 从空 schema 执行 V1 + V2，`migrationsExecuted = 2`。
- 当前版本为 V2；内置 JDBC 驱动 3 条；`system_config` 种子 30 条。
- 再次执行 `migrate()`：`migrationsExecuted = 0`，不重复迁移。

### 2. 带旧数据升级

先只迁移到 V1，插入旧结构数据，再迁移到 V2：

- 旧用户 `legacy-admin` 使用真实 BCrypt 密码哈希。
  - 迁移后密码哈希逐字节保持不变；
  - 迁移后仍可用原密码通过 BCrypt 校验；
  - `role=ADMIN`、`token_version=0`、`must_change_password=false` 正确回填。
- 旧数据源：
  - `legacy-mysql`：`driver_id` 绑定 `mysql`，JDBC URL 由 host/port/db 回填；
  - `legacy-starrocks`：默认端口回填为 `9030`；
  - `legacy-preset-url`：已有 JDBC URL 保持不变；
  - `write_policy=REQUIRE_TRANSACTION`、`version=0`、`pool_max=5`、`max_concurrency=5` 等默认值正确。
- 旧 `api_key`：
  - 2 条记录转换为 `api_token`；
  - `key_hash`、`key_prefix`、`name`、`enabled` 保留；
  - `input_plugin_code=json`、`allowed_operations_json=["INSERT"]`；
  - `allowed_tables` 从 `a,b` 转换为 `["a","b"]`，空值转换为 `[]`。
- 约束：
  - `data_source.driver_id` 外键拒绝不存在的驱动；
  - `api_token.data_source_id` 外键拒绝不存在的数据源。

### 3. 重复启动

升级到 V2 后再次执行 `migrate()`：`migrationsExecuted = 0`，版本仍为 V2，历史记录不重复。

### 4. 实际 Spring Boot 启动与二次启动

- 在空 MySQL schema 上启动实际打包的 `ai-ingest-gateway` jar，Flyway 自动执行 V1 + V2，应用启动成功，默认管理员可登录且 `mustChangePassword=true`。
- 修改管理员密码后停止应用；在同一 schema 上再次启动。
- 第二次启动日志显示 schema 已为 V2、无迁移执行；旧密码登录返回 401，新密码登录成功且 `mustChangePassword=false`；说明重复启动不会重置已有密码、不会重复迁移。
- 应用启动验证和迁移验证均使用临时 schema，验证后删除。

## 实际执行结果（脱敏）

```text
server=8.3.0
current_user=root@%
empty_schema migrations=2 repeated_migrations=0
upgrade_schema migrations=1+1 repeated_migrations=0 password_preserved=true
app_started_on_mysql=true
first_start_change_password_status=200
second_start_old_password_status=401
second_start_new_password_user=admin final_must_change=False
second_start_successful_migrations=0
RESULT=PASS
RESULT=PASS_REPEATED_START
```

说明：本次为一次性隔离验证，临时 schema 已删除；仓库默认自动化测试仍使用 H2。后续如把 MySQL 验证纳入 CI，需要提供专用隔离 MySQL 与只在该环境启用的测试配置。
