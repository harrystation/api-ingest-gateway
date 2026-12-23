# Changelog / 版本记录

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
