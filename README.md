# API 数据网关 / API Data Gateway — V1.1

[中文使用说明](docs/USER_GUIDE.zh-CN.md) | [English guide](docs/USER_GUIDE.en.md) | [部署](docs/DEPLOYMENT.md) | [OpenAPI](docs/openapi.yaml) | [验收报告](docs/FINAL_VERIFICATION_REPORT.md)

## 中文

受控的 JDBC 薄执行网关：调用方通过机器 Token 鉴权，提交表名、操作及数据/条件，由网关校验真实数据库元数据并执行参数化 SQL。支持 INSERT、SELECT、UPDATE、DELETE，不依赖 AI 平台。上游负责字段映射和业务计算，目标表需要预先创建。

V1 按单实例维护。管理后台包含账号、驱动、数据源、Token、设置、日志、审计及清理。开发用 H2，生产用独立 MySQL 元数据库；前端已打入 JAR，运行需要 JDK 17。默认端口3316。

首次空库默认管理员 admin/admin，必须改密；已有数据库密码不会被默认值覆盖。生产须设置独立密钥、初始密码及 HTTPS，参见部署文档。普通 USER 不能自行创建机器 Token；V1 由 ADMIN 管理授权。

当前发布 v1.1.0，版本主线为 V1，发布标签使用 v1.x.y；版本记录见 [CHANGELOG.md](CHANGELOG.md)。架构文档中的 V1.1 表示架构修订号，不是发布主版本 V2。

## English

A controlled, thin JDBC execution gateway for authenticated API access and structured JSON CRUD. Clients submit a table, operation and rows or conditions; the gateway validates live database metadata and executes parameterized SQL. It is independent of AI platforms. Field mapping and business calculations belong upstream; tables must already exist.

V1 targets a single instance. The admin UI manages users, JDBC drivers, data sources, machine tokens, settings, logs, audit and retention. Use H2 for development and a dedicated MySQL metadata database in production. The UI is embedded in the JAR; JDK 17 is required. Default port:3316.

On a fresh database, admin/admin requires an initial password change. Existing passwords are preserved. Configure production secrets and HTTPS before deployment. ADMIN users issue machine tokens; ordinary USER self-service application authorization is outside V1.

See the linked bilingual guides for CRUD examples, workflow HTTP-node setup, Docker networking, failure handling and deployment prerequisites.
