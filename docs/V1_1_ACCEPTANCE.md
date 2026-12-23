# V1.1.0 verification / 验收

Token列表默认有效、支持全部/已撤销筛选；撤销后单个或批量软删除，历史记录保留。批量最多100个，按ID顺序加数据库行锁，同事务写标记和审计；非法项整批回滚。新增V6，不修改既有迁移。批量按钮使用独立工具栏，与表格间隔16px。

验证：后端全量229项通过；真实MySQL Token API11项通过（含并发删除、批量回滚及状态筛选），并重跑refresh/最后管理员/设置测试；MySQL空库6个迁移、V1分段升级至V5再至V6、Token保留、重复迁移0通过。真实Edge完整后管流程通过，覆盖单个删除和批量删除；前端构建与7项会话测试通过；Redocly校验通过。

Local preview upgraded after a normal JVM shutdown and a backup of backend/data under backend/target/v1.1-local-backup-<timestamp>. Existing accounts/passwords/configuration preserved. Production upgrades require their own metadata/driver backup; see bilingual guides. No automatic30-day deletion or restore UI is implemented. Historical Token rows still retain their source references.
