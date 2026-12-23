> V1.2.0 已完成本轮复验；当前结果以 [V1_2_STEP6_ACCEPTANCE.md](V1_2_STEP6_ACCEPTANCE.md) 和 [V1_2_DEPLOYMENT.md](V1_2_DEPLOYMENT.md) 为准。下文 Step8 数字为历史结果。

# 元数据库与插件目录备份/恢复演练（Step 8）

日期：2026-12-22
基线：`c2123c3`
结果：**PASS**
环境：隔离 MySQL 测试实例 `8.3.0`；凭据从本地隔离测试配置读取后经环境变量注入 Java/应用进程，未写入仓库、脚本、命令参数、日志或本文档。

## 1. 范围与结论

本演练覆盖网关**元数据库 schema**（包含 `flyway_schema_history`）与**上传驱动/插件目录**的成对备份、恢复和恢复后重新启动，不覆盖目标业务库数据。

实际验证的结论：

- 元数据备份与恢复覆盖全部 15 张基础表（含 `flyway_schema_history`）和 52 行数据，恢复后表集合与逐表行数、外键数量均与备份一致。
- 恢复后旧管理员密码没有被重置：初始密码登录返回 401，改密后的密码登录成功且不再要求改密。
- 恢复实例使用相同的 `APP_CRYPTO_KEY`/`APP_JWT_SECRET` 启动，数据源密码仍可解密，连接测试返回 MySQL。
- 上传的驱动记录、插件 jar 文件恢复成功；源存储路径在演练中被移除，恢复实例仅从恢复后的存储目录加载驱动。
- 恢复前创建的机器 Token 仍可调用数据接口；恢复后未执行任何新迁移。
- 目标业务 schema 的表和数据没有进入元数据备份/恢复；备份前后目标业务行数保持不变。
- 演练使用的随机 schema 均以 `gateway_step8_` 为前缀，在 `finally` 中经前缀检查后再删除，清理后 `remaining=0`；没有触碰既有 schema。

## 2. 交付物

- `backend/src/test/java/com/harrystation/ingest/tools/Step8BackupRestore.java`
  - JDBC 逻辑备份/恢复工具，同 MySQL 实例内操作，不依赖 `mysqldump`/`xtrabackup`。
- `scripts/verify-step8-backup-restore.ps1`
  - 端到端真实 MySQL 演练脚本。
- `docs/BACKUP_RESTORE.md`
  - 本文档：恢复演练证据、操作说明和生产建议。

本次未修改生产代码，未新增数据库迁移；生产环境仍应使用正式备份工具，见第 6 节。

## 3. 工具行为

### 3.1 命令

所有 schema 名必须匹配 `gateway_step8_[a-z0-9_]+`。`drop` 和 `drop-batch` 在删除前逐个校验前缀；`drop-batch` 还会一次校验完所有名称后才开始删除。

```text
create <schema>
drop <schema>
drop-batch <schema> [schema...]
exists <schema>
list <schema>
fixture <schema>
backup <sourceSchema> <backupSchema>
restore <backupSchema> <restoreSchema>
relocate <schema> <oldPathPrefix> <newPathPrefix>
verify-plugins <schema> <expectedStorageRoot>
```

- `backup <source> <target>`：要求源 schema 存在、目标 schema 不存在；创建目标 schema；对源 schema 的全部 `BASE TABLE` 执行 `CREATE TABLE ... LIKE`，按非生成列逐表复制行；复制后再重建 `CREATE TABLE ... LIKE` 不会复制的外键；验证表名、逐表行数、外键数量。
- `restore <backup> <restore>`：与备份使用相同的复制和验证逻辑。
- `list`：输出表及精确行数、视图名、`flyway_history_rows`、`flyway_version`。
- `relocate`：把 `plugin_file.stored_path` 中指定的旧绝对路径前缀替换为新前缀，用于恢复目录与源目录不同的场景。
- `verify-plugins`：校验 `plugin_file` 的路径位于指定存储根目录下、文件存在且 SHA-256 与数据库记录一致。
- `fixture`：仅用于演练，创建目标业务表 `STEP8_TARGET_ITEMS` 及一行种子数据。

`flyway_schema_history` 作为普通基础表被备份和恢复。工具不复制视图、触发器、存储过程/函数或事件；当前迁移脚本未定义这些对象。复制 SQL 排除生成列。该工具仅支持同一 MySQL 实例内的 schema 到 schema 复制，不产生可跨实例搬运的备份文件。

### 3.2 演练脚本

`verify-step8-backup-restore.ps1` 的默认端口为 `3416`，启动前检查端口未被占用；`3417` 用于现有迁移验证脚本。脚本只记录并停止自己启动的进程。

流程：

1. 解析 `-ConfigPath` 指向的隔离测试 JSON，凭据仅写入当前进程环境变量。
2. 运行 Maven 打包和 test classpath 构建。
3. 创建随机的 `gateway_step8_meta_*` 与 `gateway_step8_target_*` schema，并在目标 schema 中创建业务表和种子行。
4. 在空 meta schema 和临时存储根目录上启动第一个打包应用。
5. 通过 HTTP：初始管理员登录、改密、用新密码重新登录；上传 MySQL Connector/J 作为自定义驱动（code=`step8mysql`）；创建指向目标 schema 的数据源；连接测试；创建机器 Token；执行一次 INSERT 数据调用。
6. 停止应用，备份 meta schema，并将整个存储目录复制到备份目录；校验备份 schema 与源 schema 的表/行一致，插件文件 SHA-256 一致。
7. 移走源存储路径以模拟原目录丢失；把 meta 备份恢复成新的 schema，把存储备份恢复到新的存储目录；校验恢复 schema 与备份一致，恢复文件哈希一致；将恢复 schema 中的 `plugin_file.stored_path` 从旧存储前缀重定位到新存储前缀并校验。
8. 在恢复 schema 和恢复存储目录上启动**新的**打包应用实例，启动时继承相同的 `APP_CRYPTO_KEY`/`APP_JWT_SECRET`。
9. 在恢复实例上验证：初始密码 401、改密后的密码可登录且不强制改密、驱动记录和自定义驱动可用、数据源连接测试成功、恢复前创建的 Token 仍可执行 INSERT；迁移历史行数不变、启动日志没有迁移执行、没有驱动加载失败日志；目标业务表不在元数据备份/恢复 schema 中，目标业务行数从 2 行（种子 + 恢复前调用）到恢复后仍为 2，恢复后调用成功后为 3。
10. `finally` 中停止本次启动的进程，按前缀检查删除四个随机 schema 并确认 `remaining=0`，最后恢复本次修改过的环境变量。

脚本不会打印密码、Token、JDBC URL 中的凭据或管理员会话；`APP_CRYPTO_KEY`/`APP_JWT_SECRET` 只输出来源（`environment` 或 `application-default`），不输出值。本次演练的运行环境未设置这两个变量，因此两个实例均使用 `application.properties` 的同一默认值；部署时应在密钥管理/环境中显式设置相同值，并保持两次启动一致。

## 4. 实际执行记录

以下命令实际执行于 `D:\ai\work_space\deepseek\ai-ingest-gateway`。隔离配置路径以 `<隔离测试配置>` 表示。

### 4.1 备份/恢复演练

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-step8-backup-restore.ps1 `
  -ConfigPath '<隔离测试配置>'
```

退出码：`0`。脚本内部会执行 `backend\mvnw.cmd -q -DskipTests package` 与 `backend\mvnw.cmd -q -DskipTests test-compile dependency:build-classpath ...`。

实际输出：

```text
dedicated_port=3416 free=true
crypto_key_source=application-default jwt_secret_source=application-default
target_fixture_rows=1
first_app_started=true
admin_password_changed=true old_password_status=401
driver_uploaded=true code=step8mysql
datasource_created=true first_connection_test=PASS product=MySQL
machine_token_created=true
first_data_call=OK affectedRows=1
target_rows_before_backup=2
first_app_stopped=true
meta_schema_before_backup tables=15 rows=52 flyway_rows=5 flyway_version=5
meta_backup_tables=15 meta_backup_rows=52 backup_matches_meta=true flyway_schema_history_in_backup=true
plugin_backup_files=1 file_hashes_match=true
source_storage_path_removed=true
plugin_restore_files=1 file_hashes_match=true
plugin_paths_relocated=1 plugin_files_verified=1
meta_restore_tables=15 meta_restore_rows=52 restore_matches_backup=true
restored_app_started=true
restored_admin_login=true restored_old_password_status=401
restored_driver_record=true restored_connection_test=PASS product=MySQL
target_rows_after_restore_before_call=2 target_not_in_meta_backup=true target_not_in_meta_restore=true
restored_token_data_call=OK affectedRows=1 target_rows_after_call=3
restored_migrations_applied=0 flyway_rows_before=5 flyway_rows_after=5
restored_app_stopped=true
schemas_dropped=true remaining=0
RESULT=PASS
```

本次演练产物位于 `backend\target\step8-drill-bf7578b2e6f2\`（已被 Git 忽略），包含两个实例的日志、元数据备份 schema 的插件文件备份、模拟丢失的源存储目录和恢复存储目录。

首次启动时 Flyway 在空的 meta schema 上执行了 5 个迁移（日志示例）：

```text
Successfully applied 5 migrations to schema `gateway_step8_meta_bf7578b2e6f2`, now at version v5
```

恢复实例启动时：

```text
Schema `gateway_step8_rst_bf7578b2e6f2` is up to date. No migration necessary.
```

两次启动均使用本次脚本启动的 Java 进程；`3416` 在启动前已检查为空闲，演练结束后不再监听。`3316` 未使用。

### 4.2 现有迁移验证与重复启动

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-mysql-migration.ps1 `
  -ConfigPath '<隔离测试配置>' `
  -WithAppStartup `
  -AppPort 3417
```

退出码：`0`。该脚本在隔离实例上创建/删除自己的随机 schema，并实际打包、启动、停止应用两次。脱敏后的关键结果：

```text
server=8.3.0
empty_schema migrations=5 repeated_migrations=0
upgrade_schema migrations=1+4 repeated_migrations=0 password_preserved=true
RESULT=PASS
app_startup=PASS repeated_startup=PASS second_start_migrations=0
RESULT=PASS
```

- 空 schema：执行 V1–V5，重复迁移为 0。
- 旧数据升级：先执行 V1，再执行 V2–V5，旧密码哈希保持可用，重复迁移为 0。
- 真实打包应用在 MySQL 上首次启动、改密、停止后二次启动：旧密码 401、新密码登录成功、第二次启动未执行迁移。

`3417` 在启动前已检查为空闲，结束后不再监听。

### 4.3 工具可用性检查

在当前机器上执行 `Get-Command mysqldump.exe`、`Get-Command mysql.exe`、`Get-Command xtrabackup.exe`，均未找到。因此本次无法执行 `mysqldump`/`xtrabackup` 路径；交付的 JDBC 工具是可实际运行的替代演练实现，但不能作为生产备份方案。

## 5. 断言与证据对照

| 恢复验收要求 | 实际证据 |
| --- | --- |
| 新 meta schema 从零迁移并启动 | 首实例启动日志 `Successfully applied 5 migrations ... now at version v5`；备份前 `tables=15 rows=52 flyway_rows=5 flyway_version=5` |
| 管理员旧密码不被重置且新密码可登录 | 恢复后初始密码 `restored_old_password_status=401`；改密后密码 `restored_admin_login=true` 且 `mustChangePassword=false` |
| 数据源密码仍可解密、连接测试成功 | 恢复后 `restored_connection_test=PASS product=MySQL`；`plugin_paths_relocated=1 plugin_files_verified=1` |
| 上传驱动已恢复并可加载 | 驱动记录 `restored_driver_record=true`（`jarSha256` 与上传响应一致）；恢复存储下文件存在且哈希匹配；恢复后连接测试及数据调用成功 |
| 既有机器 Token 可用于数据调用 | 使用备份前创建的同一 Token，恢复后 INSERT 返回 `OK affectedRows=1` |
| 不执行新迁移 | 恢复后 `restored_migrations_applied=0`，`flyway_rows_before=5 flyway_rows_after=5`，启动日志为 `No migration necessary` |
| 目标业务数据未被备份/恢复 | `target_not_in_meta_backup=true target_not_in_meta_restore=true`；目标业务行数恢复前后均保持 2，恢复后调用成功后为 3 |
| 随机 schema 安全清理，不触碰既有 schema | 工具只接受 `gateway_step8_*`；`finally` 中 `drop-batch` 先校验全部名称；`schemas_dropped=true remaining=0` |
| 只停止本次启动的进程、专用端口 | 启动前 `dedicated_port=3416 free=true` / `3417` 检查；脚本按记录的 PID 停止进程；运行结束后两个端口均无监听 |

## 6. 生产备份建议与 caveat

**本次交付的 JDBC 逻辑同实例复制工具只用于 Step 8 验收演练，不应直接作为生产备份方案。** 当前机器没有 `mysqldump`、`mysql` 或 `xtrabackup` 客户端；生产部署应由运维使用正式备份系统，并至少满足：

1. **使用一致快照**
   - MySQL：使用 `mysqldump --single-transaction --routines --triggers --events`（如需包含这些对象）或在维护窗口停止写入后备份；物理备份可使用 Percona XtraBackup 或云数据库快照。`--single-transaction` 对 InnoDB 一致性有效，对 MyISAM 不保证；不要在其他事务持续写入时假设跨表一致。
   - 另可按 RPO 要求启用 binlog/PITR；备份文件应加密、异地保存、设置保留期并定期演练恢复。
2. **元数据库、插件目录和密钥成对管理**
   - 元数据库与 `APP_STORAGE_ROOT`（至少 `plugins/jdbc`）必须在同一恢复点成对备份。
   - `APP_CRYPTO_KEY` 必须由 secret manager 保存并在恢复时提供；丢失或更换会导致 `data_source.password_cipher` 无法解密。`APP_JWT_SECRET` 同样从部署密钥恢复；保持相同可避免管理访问 Token 失效。
   - 不要把密钥、数据库密码或 Token 放进备份 SQL、插件目录、日志、命令参数或 Git。
3. **只备份网关元数据，不备份目标业务库**
   - 本次工具只复制元数据 schema；目标业务 schema 属于各目标库运维方，不应混入网关备份或恢复范围。上线前应确认目标库自身具备独立备份。
4. **恢复后核对插件路径**
   - `plugin_file.stored_path` 在数据库中保存的是上传时的绝对路径。生产恢复如果存储根目录与源目录不同，必须把该前缀迁移到新根目录（本次演练使用 `relocate` helper），否则驱动会找不到 jar。
   - 首选把存储恢复到原绝对路径；如果必须换路径，恢复后应校验每个 `plugin_file` 的文件存在且 SHA-256 匹配（本次使用 `verify-plugins`）。
5. **恢复验证**
   - 核对 `flyway_schema_history` 版本与行数、启动日志无新迁移、管理员密码、数据源连接测试、自定义驱动加载和机器 Token 调用均通过后再接入流量。

### 已知限制 / 未覆盖

- 未验证跨 MySQL 实例恢复、异地备份、备份加密、长期保留、binlog/PITR 或大数据量耗时；本次只验证同一隔离实例内的逻辑复制。
- 未在持续写入并发下做一致性快照验证；演练在停止应用后备份。
- 工具不复制视图、触发器、存储过程/函数和事件；当前网关迁移没有这些对象，生产若新增必须同步更新备份方案。
- 本次验证的隔离测试配置、随机 schema 和临时存储目录都不在生产环境；`3316` 未被占用也未使用。
- 由于本机没有 `mysqldump`/`xtrabackup`，这些建议未在本机实际执行，属于生产运维要求。

## 7. 复验

```powershell
cd D:\ai\work_space\deepseek\ai-ingest-gateway

# 备份/恢复 + 恢复后新实例启动验证（会打包、启动/停止自己的进程、创建并清理随机 schema）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-step8-backup-restore.ps1 `
  -ConfigPath '<隔离测试配置>'

# 现有迁移验证 + 重复启动验证（会打包、启动/停止自己的进程、创建并清理随机 schema）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-mysql-migration.ps1 `
  -ConfigPath '<隔离测试配置>' `
  -WithAppStartup `
  -AppPort 3417
```

两个脚本均需 `JAVA_HOME` 指向 JDK 17，并需要一个隔离 MySQL 测试实例。执行策略禁止直接运行 `.ps1` 时，使用上面的 `powershell.exe -NoProfile -ExecutionPolicy Bypass -File` 形式。
