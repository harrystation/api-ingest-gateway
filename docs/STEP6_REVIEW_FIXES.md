# Step 6 Review 直接修复记录

本轮修复两项并发/停机缺陷，未进入第7步，未提交、推送或部署。后续收录 commit：`a891517 fix(step6): enforce drain units and expired queue checks`。

1. shutdownDataPlane 原来把 shutdownDrainMillis 直接加到 System.nanoTime，默认30000毫秒实际只等待30000纳秒。改为 TimeUnit.MILLISECONDS.toNanos 后计算截止时间。新增测试让在途任务跨越200毫秒，确认仍处于正常排空期，未提前返回停机超时错误，随后允许任务完成。
2. dispatchLocked 原来只依赖timer回调淘汰过期排队任务；timer延迟时，已过期任务可能获得执行权。现在出队时再次按单调时钟检查捕获的queueDeadlineNanos，超时任务取消guard、释放预算、更新超时指标，并在调度锁外返回429 DATA_QUEUE_TIMEOUT。新增测试人为推进任务期限、保留未触发的原timer回调，释放执行槽后确认任务不运行且预算回零。

验证：完整后端168 tests，0 failures，0 errors，0 skipped，退出码0；mvnw.cmd -q -DskipTests package退出码0；git diff --check通过。本轮未独立重跑真实MySQL IT，既有MySQL记录属于实施者此前交付。

修改：DataExecutionPool.java、DataRequestTask.java、DataExecutionPoolTests.java。后续AI先收录工作区修复，再开始第7步。