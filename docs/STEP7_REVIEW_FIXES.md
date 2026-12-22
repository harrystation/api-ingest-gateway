# Step 7 Review 直接修复

1. 驱动目录重启生效语义：JdbcDriverService 现在捕获启动时的 storage.jdbc-dir，上传一直使用该快照。AdminSettingsService 显示实际启动目录作为effectiveValue；修改持久化目录后pendingRestart=true，不自动移动既有文件。新增测试验证持久化值变化不影响当前值。
2. 动态配置缓存回填竞态：旧查询可能在更新失效缓存后才完成并写回旧值。SystemConfigService 增加缓存代次，失效时整批清空，过期查询结果不得发布，并重读当前值。新增确定性交错测试覆盖注册开关更新后旧值不能复活。

完整H2后端187项测试通过，失败/错误/跳过均为0，退出码0；git diff --check通过。本轮未重跑真实MySQL IT或浏览器联调，未改前端或迁移。

现有明确边界保持：驱动/数据源/清理的fallback审计不是崩溃原子的成功审计保证；失败会写服务端错误日志。清理仅单实例互斥；OpenAPI operationId警告留作整理项。本次未提交、推送或部署。后续AI先收录工作区修复，再进入第8步。