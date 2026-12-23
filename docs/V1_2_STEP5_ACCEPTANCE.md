# V1.2 Step 5 验收记录

状态：**已实现并完成前端测试、H2 后端回归、真实 MySQL 回归、隔离实例真实浏览器验收和中英手册；等待 review。** 停在第 5 步；不进入第 6 步、不推送、不部署、不停止现有预览、未改 V1～V8、未提升版本。

## 基线与提交

- 基线：`faecb0f`（Step 4 修复：复合主键 KEY_SEQ 顺序、includeSample 默认值和真实 MySQL 回归；迁移 V1～V8）。
- `bd8273e`：授权响应增加服务端 `userTokensRevoked` 数量；H2 断言。
- `4960d1b`：ADMIN 用户授权/数据源能力/Token 归属页面，USER 我的数据源/我的 Token，角色路由、能力交集和重新构建的嵌入静态资源。
- `100889d`：前端角色/表身份/能力/异步 scope 测试、隔离真实浏览器脚本与 V1.2 浏览器验收场景。
- 验收/文档提交：本提交。
- 未新增迁移，V1～V8 未修改；`pom.xml`/前端版本未提升；现有 3316 预览 PID 33308 未停止或修改；未推送、未部署。

## 实际实现

### ADMIN

- 数据源表单新增 CRUD 上限和独立 `allowTableInfo`，至少一项能力；完整加载后才能提交，`version` 冲突显示并重新加载列表而不自动覆盖，能力收缩有确认，停用提示为暂停而非撤销。
- “用户与授权”折叠菜单包含“用户管理”和“用户授权”。用户授权页支持 USER 选择、当前/历史/全部、创建、编辑、撤销；表身份使用 catalog/schema/table，能力只能选择数据源当前上限；支持 table-info-only 和停用 USER 预配置。
- 授权页同时展示保存能力和 effective 能力，并给出停用/撤销/数据源上限/结构未生效的原因；编辑/撤销前明确关联 USER Token 将失效，成功后显示服务端 `userTokensRevoked`；409 保留未提交表单并显示服务端最新版本/内容，用户可显式载入服务端最新内容。
- “访问 Token”显示 ADMIN/USER 归属、授权/版本、配置权限和当前有效范围，支持 `ownerType`/`ownerUserId` 筛选；管理 USER Token 时归属用户、授权、数据源只读；ADMIN 新建仍为 ADMIN Token；保留一次性明文、撤销、轮换和批量删除。
- 数据源表/列、授权表元数据失败与空列表分开展示；批量删除工具栏和表格间距保持。

### USER

- 只显示“我的数据源”“我的 Token”和账号操作；直接输入 ADMIN URL 被路由守卫重定向，ADMIN 访问 USER 数据页同样拒绝；首次改密优先。
- “我的数据源”只调用 `/api/me/data-sources` 和 `/api/me/data-sources/{id}/tables|columns`，展示名称、授权表、有效 CRUD/查看结构；无 JDBC URL、数据库用户名/密码、驱动或连接池。无 table-info 时表/列入口关闭，但保留创建 CRUD Token 的入口。
- “我的 Token”实现分页、详情、创建、编辑、轮换、撤销、单删和批删（最多 100）。创建只能选当前授权数据源、授权表子集、有效操作子集、table-info 和有效期；插件固定 `json`；服务端决定 owner/user/grant/grantVersion；允许 table-info-only；至少一张表和一项能力。
- 已撤销 Token 才能删除；轮换生成新 Token 并立即撤销旧 Token；分页在末页删除后回退合法页码；他人/不存在/归档 Token 使用安全 404（后端契约）。
- 明文 Token 只存在于创建/轮换结果弹窗的本地内存态；关闭、离开、换号、会话清理立即清除；不写 localStorage/sessionStorage、URL、列表或日志。慢请求由每页独立 async scope 和会话 generation 双重保护。
- 失去授权或数据源暂停时仍可刷新/清理自己的旧 Token；重新授权不会恢复旧 Token；数据源暂停是暂停，恢复后按当前权限交集计算。

### table-info、文档与示例

- Step 4 的 `POST /api/v1/table-info` 已接入使用手册：默认 `includeSample=false`，true 需要当前有效 SELECT，样本最多 10 行并带 truncated；primaryKeys 按 JDBC KEY_SEQ；参考 DDL 不保证完整复建索引/触发器等；表不存在/无权统一 403；日志 TABLE_INFO 不含 DDL/列/样本/凭据。
- 新增 `examples/table_info.py`、`examples/TableInfo.java`；原有 `examples/batch_insert.py`、`examples/BatchInsert.java` 和 rows.jsonl 保留。中英手册描述 ADMIN 建 USER → 配置数据源能力 → 用户授权 → USER 首次改密 → 自助 Token → 业务 Bearer 调用，以及分批事务边界、不确定结果不重试、requestId 不幂等、端口 3316 和生产 HTTPS。
- README、中英 USER_GUIDE、OpenAPI `1.2.0-step5`、授权 API、设计、验收计划、实施计划和 Step 5 执行计划同步。

## 测试结果

### 后端 H2

`backend` 下 `.\mvnw.cmd -q test`：

- **57 个 H2 测试类、296 项通过，0 失败/0 错误。**
- Step 5 后端改动为 `DataSourceGrantResponse.userTokensRevoked` 与 `UserTokenApiTests` 断言；未增加测试类/迁移。Step 4 修复基线 `faecb0f` 的 H2 总量为 296。

### 前端

`frontend` 下 `pnpm test`：**13 项通过**（原会话竞态 7 项 + Step 5 角色/表身份/能力交集/异步 scope 6 项），0 失败。`pnpm build` 成功，生成 `backend/src/main/resources/static/assets/index-7-pqznM8.js`（1,285,391 bytes）和 `index-Dt-dE2U7.css`；仅提示单个 chunk 超过 500 kB。

### 真实 MySQL

MySQL 8.3.0，配置从本地测试 JSON 程序化读取，凭据只进入进程环境变量，随机临时 schema；未写入 Git、报告或命令参数。

- `verify-v12-step4-mysql.ps1`：`RESULT=PASS`；V8 空库/V1→V8/V7→V8 迁移基线通过，`MySqlStep4IT` 4 项、`MySqlUserTokenIT` 3 项通过。
- `verify-v12-step2-mysql.ps1`：`MySqlGrantIT` 3 项通过。
- 后端改动后重跑；未改变 MySQL 迁移/表结构。

### 隔离实例真实浏览器

`scripts/verify-v12-step5-browser.ps1` 从源码临时目录打包（排除 data、运行数据库和 target），启动独立端口 `3320`、临时 H2 元数据库和目标 H2（11 行 AI_SCORE/OTHER_TABLE），真实 Edge 无头执行 `frontend/tests/v12-step5.e2e.mjs`，结果 **`V12_STEP5_BROWSER_OK` / `BROWSER_RESULT=PASS`**。现有 3316 预览未停止。截图 19 张见 [docs/step5-screenshots](step5-screenshots/)（测试账号、本地 H2 路径；无生产凭据、无明文 Token）。

覆盖并通过：

1. ADMIN 首次改密、数据源创建/测试/能力收缩、用户与授权菜单、Token 归属筛选、只读 USER Token 编辑、日志 TABLE_INFO 筛选。
2. 数据源只有 INSERT/DELETE 时，授权对话框不出现 SELECT/UPDATE 选项。
3. A/B 两个 USER 首次改密；USER 菜单、直接 ADMIN URL 拒绝；A/B 数据源投影隔离。
4. A 创建 table-info-only 与 CRUD-only Token；table-info 默认 false 成功，无 SELECT 样本 403，table-info-only 插入 403，CRUD-only 插入 200，SELECT/越权表 403。
5. B 登录看不到 A 的 Token/明文；B 用 A 的 Token ID 得到 404；B 自己的 Token 可插入；A 可访问自己的 Token。
6. 轮换使旧 Token 401、新 Token 插入成功；撤销、单删；批量 21 个跨两页，删除末页后回退第 1 页。
7. 授权编辑撤销 A 的关联 Token并显示服务端数量 3；编辑后的旧 Token 401；撤销授权显示 1；重新授权生成新授权但旧 Token 仍 401。
8. 数据源暂停时 USER 数据源隐藏、Token 标“当前不可用”、table-info 503；恢复后 table-info 200。
9. 停用 A 后旧会话 `/api/auth/me` 401、Token 401，浏览器刷新回登录；恢复后旧 Token 仍 401；停用不复活旧 Token。
10. B 的授权被并发修改后 UI 保存得到 409，表单内容保留并显示服务端最新版本。
11. 故障数据源在授权对话框显示“表元数据加载失败”，不是空列表。
12. 验证数据源/Token 的 SELECT 确认 AI_SCORE 目标增量为 15 行、OTHER_TABLE 为 0；越权写入无副作用。
13. 同上下文 A 退出后登录 B，B 页面和 localStorage 不含 A 的 Token 明文或 Token 名称。
14. 1024 像素窄屏、长 H2 catalog/table 名称和长路径下页面/表格仍可用。

### OpenAPI 与打包

- OpenAPI `1.2.0-step5`，**56 paths / 73 唯一 operationId**；授权 schema 含 `userTokensRevoked`；`DataSourceGrant` 更新/撤销描述为同事务撤销 USER Token；`/api/v1/table-info`、`ApiDataResponse` 的 TABLE_INFO 分支和 TABLE_INFO 日志筛选保持。
- 隔离临时源目录打包：`ai-ingest-gateway-1.1.0.jar`，**31,516,747 bytes**，SHA-256 `398E331E510B90FB3F2E33789B2F0257E09EE93160074710B317209BD6A85CE3`。嵌入静态资源确为 Step 5 新构建；未停止/覆盖运行中的 3316 预览。

## 未覆盖与已知限制

- 鉴权后的慢响应和双击重复提交没有在浏览器中人为注入延迟；异步 scope 6 项测试和会话竞态 7 项测试覆盖状态保护，所有表单有 `saving` 防重入。没有单独的双击浏览器断言。
- 旧 V1.1 `step7-admin.e2e.mjs` 的 USER no-access 断言已被 Step 5 角色设计取代，未重跑完整旧浏览器脚本；Step 5 浏览器脚本覆盖 ADMIN 登录、数据源、用户、授权、Token、日志与 TABLE_INFO，但未重测驱动上传 UI、旧 API Key、审计/清理/设置的全部 V1.1 页面。
- 浏览器验收使用隔离 H2 元数据库/目标库和真实 Edge；未做真实 MySQL 浏览器、生产网络、HTTPS 反向代理、多实例集群或 Step 6 发布验收。
- 隔离浏览器临时 JAR 由脚本构建并在结束后清理；最终隔离打包 hash 来自同一源码的独立临时构建，未覆盖 `backend/target` 中被预览锁定的 JAR。
- 没有新增迁移；无需数据库升级。V1～V8 保持。
- 截图是测试账号和本地 H2 文件路径，未包含生产连接信息或一次性明文；如需对外发布，应在 Step 6 再按发布环境重新截取。
- 前端单 chunk 大于 500 kB 仅构建警告，未做代码分割优化。

## 停止状态

Step 5 完成并停在 review。未推送、未部署、未停止现有预览、未修改运行服务器、未进入 Step 6。
