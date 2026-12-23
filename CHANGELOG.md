# Changelog / 版本记录

## v1.2.0 — 2026-12-23

- ADMIN 可设置数据源 CRUD 上限、独立表结构权限并授予 USER 指定表与能力；USER 自助管理自己的 JSON 机器 Token。
- 新增受控 POST /api/v1/table-info，支持参考 DDL、主键、最终有效权限和最多 10 行样本。
- 授权修改/撤销和用户停用使关联 USER Token 失效；数据源停用仅暂停；历史 Token 保持 ADMIN，结构权限默认关闭。
- 修复 Token 明文异步回填、元数据串列、复合主键顺序和框架 4xx 错误映射；保留旧 /api/insert 合同。
- 新增 V7/V8，保留历史迁移；升级需成对备份元数据库、驱动与私有配置。单实例支持，非集群授权/限流。
- ADMIN data-source ceilings and user grants; USER self-service JSON machine tokens with ownership isolation.
- Controlled table-info with DDL, primary keys, effective permissions and up to ten sample rows.
- Atomic USER-token invalidation on grant changes/user disablement; source disablement pauses access. Legacy tokens remain ADMIN without table-info.
- Fixes stale secret/metadata responses, composite-key ordering and safe framework HTTP errors. Existing insert API remains compatible.
- Adds migrations V7/V8. Back up metadata, drivers and private configuration before upgrading; single-instance support only.

## v1.0.0

- API 数据网关：平台无关的机器Token鉴权与JSON JDBC CRUD，单实例V1。
- 包含已验收的账号会话、驱动/数据源、调度与事务、审计和清理，以及配置竞态、密码字节边界和驱动注册清理修复。
- 新增中英文使用说明、通用平台HTTP节点配置和旧demo迁移说明。
- API Data Gateway: platform-independent authenticated JSON JDBC CRUD for a single-instance V1 deployment.
- Includes verified authentication, driver/data-source management, bounded scheduling, transactions, audit/retention and reliability fixes.
- Adds Chinese/English user guides, generic workflow HTTP-node setup and legacy-demo migration instructions.

架构V1.1为设计修订号；发布主版本保持V1。Architecture V1.1 is a design revision; release major remains V1.

## v1.1.0

- Token页面默认只显示有效凭据，新增状态筛选及已撤销Token单个/批量软删除。
- 保留原撤销API和历史记录；删除与审计同事务，批量失败全部回滚；新增V6归档标记表。
- Active-by-default token UI, state filters and single/batch soft deletion of revoked tokens. Existing revocation API and history retained; transactional audit and atomic batches. Adds schema V6.
