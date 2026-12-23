# API 数据网关 / API Data Gateway — V1.2.0

[中文使用说明](docs/USER_GUIDE.zh-CN.md) | [English guide](docs/USER_GUIDE.en.md) | [部署](docs/DEPLOYMENT.md) | [OpenAPI](docs/openapi.yaml) | [Step 5 验收](docs/V1_2_STEP5_ACCEPTANCE.md) | [V1.1 验收报告](docs/FINAL_VERIFICATION_REPORT.md)

## 中文

受控的 JDBC 薄执行网关：调用方通过机器 Token 鉴权，提交表名、操作及数据/条件，由网关校验真实数据库元数据并执行参数化 SQL。支持 INSERT、SELECT、UPDATE、DELETE，不依赖 AI 平台。上游负责字段映射和业务计算，目标表需要预先创建。

V1 按单实例维护。管理后台包含账号、驱动、数据源、Token、设置、日志、审计及清理。开发用 H2，生产用独立 MySQL 元数据库；前端已打入 JAR，运行需要 JDK 17。默认端口3316。

首次空库默认管理员 admin/admin，必须改密；已有数据库密码不会被默认值覆盖。生产须设置独立密钥、初始密码及 HTTPS，参见部署文档。

V1.2.0 已实现 ADMIN 用户数据源授权和 USER 自助：ADMIN 在“用户与授权”中配置数据源 CRUD 上限、独立 `allowTableInfo` 和用户表/操作授权；USER 登录后只能看到授权投影，在“我的数据源”和“我的 Token”中自助创建、编辑、轮换、撤销、删除 Token（`json` 插件固定），支持 table-info-only Token。修改/撤销授权或停用用户会使关联 USER Token 失效，恢复授权不会复活旧 Token；停用数据源是暂停，恢复后按当前权限计算。机器 Token 通过 `POST /api/v1/data` 和独立 `POST /api/v1/table-info` 调用；明文 Token 只在创建/轮换结果中显示一次。

发行版本为 v1.2.0，schema V8。升级前备份元数据库、驱动和私有配置；已有账号密码保留。最终验收见 [V1.2 发布验收](docs/V1_2_STEP6_ACCEPTANCE.md)。版本记录见 [CHANGELOG.md](CHANGELOG.md)。

## English

A controlled, thin JDBC execution gateway for authenticated API access and structured JSON CRUD. Clients submit a table, operation and rows or conditions; the gateway validates live database metadata and executes parameterized SQL. It is independent of AI platforms. Field mapping and business calculations belong upstream; tables must already exist.

V1 targets a single instance. The admin UI manages users, JDBC drivers, data sources, machine tokens, settings, logs, audit and retention. Use H2 for development and a dedicated MySQL metadata database in production. The UI is embedded in the JAR; JDK 17 is required. Default port:3316.

On a fresh database, admin/admin requires an initial password change. Existing passwords are preserved. Configure production secrets and HTTPS before deployment.

V1.2.0 adds ADMIN user data-source grants and USER self-service. ADMIN configures data-source CRUD ceilings, an independent `allowTableInfo` switch and per-user table/operation grants. USER accounts see only a safe authorization projection and can create, edit, rotate, revoke and delete their own JSON machine tokens, including table-info-only tokens. Editing/revoking a grant or disabling a user invalidates associated USER tokens; restoring authorization does not revive old tokens. Pausing a data source is temporary and resumes under current permissions. Machine tokens call `POST /api/v1/data` and the separate `POST /api/v1/table-info`; plaintext is shown once.

Release v1.2.0 uses schema V8. Back up metadata, JDBC drivers and private configuration before upgrading; existing passwords are preserved. See the [release acceptance](docs/V1_2_STEP6_ACCEPTANCE.md) and bilingual guides for CRUD, table-info, batching and recovery.
