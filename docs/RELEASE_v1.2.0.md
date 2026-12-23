# API Data Gateway v1.2.0 / API 数据网关 v1.2.0

## 中文

- ADMIN 为 USER 分配数据源、真实表范围、CRUD 能力和独立的表结构权限。
- USER 在“我的数据源 / 我的 Token”中自助管理 JSON 机器 Token；不同账号严格隔离。
- 新增 POST /api/v1/table-info：结构化列、按数据库顺序的主键、参考 DDL、有效权限，可选最多 10 行样本。样本另需 SELECT 权限。
- 授权编辑/撤销或用户停用使关联 USER Token 失效；数据源停用是暂停。历史 Token 保持 ADMIN，默认不获得表结构权限。
- 修复跨会话 Token 明文回填、旧列响应串页、复合主键顺序、可选参数默认值，以及框架 4xx 被兜底成 500。
- 保留现有 CRUD 和旧 /api/insert 数值响应合同；并发控制、事务、脱敏、日志、审计与清理继续共用既有链路。

升级：JDK 17、独立 MySQL 元数据库、单实例。V1～V6 不变，Flyway 执行 V7/V8。先备份元数据库、驱动和私有配置；保持加密/JWT 密钥不变，已有密码不重置。回退须恢复对应元数据库备份，不能只替换旧 JAR。

使用流程：ADMIN 建用户并授予数据源/表/能力 → USER 登录并首次改密 → 自助创建 Token → 应用携带 Bearer Token 调用。Python/Java 分批写入和 table-info 示例见 examples/，完整说明见 docs/USER_GUIDE.zh-CN.md。

## English

- ADMIN data-source grants define real table scopes, CRUD ceilings and independent table-info permission.
- USER accounts manage their own JSON machine tokens through My Data Sources / My Tokens.
- POST /api/v1/table-info returns columns, ordered primary keys, reference DDL and effective permissions; optional samples require SELECT and return at most ten rows.
- Grant changes/revocation and user disablement invalidate associated USER tokens. Source disablement pauses access. Legacy tokens remain ADMIN without table-info permission.
- Fixes stale secret/metadata responses, composite-key ordering, optional sampling defaults and safe framework HTTP error status preservation.
- Existing CRUD, legacy insert responses, bounded scheduling, transactions, audit and retention remain compatible.

Upgrade requires JDK 17, a dedicated MySQL metadata database and a single application instance. Migrations V1–V6 are unchanged; Flyway applies V7/V8. Back up metadata, drivers and private configuration first. Preserve encryption/JWT keys and existing passwords. Rollback requires restoring the matching metadata backup, not merely replacing the JAR.

Workflow: ADMIN creates a user and grants source/table capabilities; USER changes the initial password and creates a machine token; the application calls the API using Bearer authentication. Python/Java batching and table-info examples are included. See docs/USER_GUIDE.en.md.

## Artifacts

- ai-ingest-gateway-1.2.0.jar (UI embedded / 内置前端)
- SHA256SUMS.txt
- Documentation and examples are included in the source archive.
- Single-instance support; no distributed rate limits/cleanup coordination, application-member model, complex SQL DSL or automatic retries of uncertain writes.