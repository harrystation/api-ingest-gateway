# Step 3 认证与机器 Token 交付记录

日期：2026-12-22  
范围：登录/注册开关/首次改密、JWT access + 旋转 refresh 会话、登录失败锁定、机器 Token 管理、可复用 Token 认证与作用域校验、管理前端恢复、OpenAPI；以及 review 后的最后管理员并发保护、前端会话代次和 Cookie 写入顺序修复。

## 1. 完成内容

### 认证与会话

- Spring MVC 拦截器校验 `Authorization: Bearer <JWT>`；access token 只在前端内存中保存。
- refresh token 只保存 SHA-256 哈希，浏览器端放在 HttpOnly、`SameSite=Strict`、`Path=/api/auth` cookie 中；生产通过 `app.security.cookie-secure=true` 启用 Secure。
- 登录使用 JSON；`/api/auth/refresh` 与 `/api/auth/logout` 校验允许的 Origin 和 CSRF（`csrf_token` cookie + `X-CSRF-Token` 请求头）。
- 空库默认管理员 `admin/admin`，首次登录 `mustChangePassword=true`；旧库已有用户密码不会被重置。
- 注册默认关闭；`public-config` 返回真实开关；注册请求只接受 `username`/`password`，新用户角色固定 `USER`，角色注入被拒绝；关闭注册不影响已有用户登录。
- 登录失败按用户名和客户端 IP 分别计数，达到 `auth.login.max-failures` 后按 `auth.login.lock-minutes` 锁定；成功登录清零；两个计数缓存均有界；锁定返回 429 `LOGIN_LOCKED` 和 `Retry-After`。
- 修改密码、管理员重置密码、停用/改角色会递增 `token_version` 并撤销 refresh token，旧 access token 失效。
- refresh 轮换使用同一数据库事务和用户/refresh 行锁；覆盖插入失败回滚、同一 token 并发刷新、已消费 token 重放撤销 family、已撤销 family 不再发出有效 token、改密/停用与刷新并发等场景。family 撤销不随异常回滚。

### 机器 Token 与输入插件

- 管理端 token 支持列表、详情、创建、编辑、撤销、轮换；只存哈希和前缀，明文仅在创建/轮换响应返回一次。
- token 绑定数据源、输入插件（默认 `json`）、允许表、允许操作、启用状态和可选过期时间；创建/更新校验数据源状态、插件存在性和插件操作覆盖。
- 允许表使用 `{catalog, schema, table}` 精确身份；省略/空白 catalog/schema 归一化为 `null`；按三字段精确匹配，不使用通配符或同名表扩展。
- 撤销保留记录且不可通过启用恢复；轮换在同一事务中创建新 token 并撤销旧 token；数据源删除继续受引用保护。
- 机器 Token 与管理员 JWT 不互通；提供可复用的 Token 认证/作用域服务，未实现 `/api/v1/data`。
- 已安装插件列表现有内置 JSON 插件，声明支持 `INSERT/SELECT/UPDATE/DELETE`；输入插件注册表按 code 提供查询和操作覆盖校验。
- 旧 `/api/insert` 和旧 API Key 接口保持兼容。

### 前端

- 恢复 JSON 登录、内存 access token、HttpOnly refresh cookie、页面刷新恢复会话。
- 并发 401 合并刷新：共享刷新 Promise，并在 token 已由其他请求刷新时复用新 token，避免重复轮换。
- 只对安全方法（GET/HEAD/OPTIONS）自动重试；POST/PUT/DELETE/上传不自动重放。
- 刷新失败清理本地会话并返回登录页。
- 新增/恢复页面：注册、首次改密、无权限提示、数据源、驱动、访问 Token、旧 API Key、调用日志。
- 登录页按 `public-config` 隐藏注册入口；注册页在关闭时显示“注册未开放”。
- Token 页面支持选择数据源、输入插件、允许表和允许操作；创建/轮换后的明文在一次性弹窗展示。

### 接口与文档

- 新增 [docs/openapi.yaml](openapi.yaml)，覆盖认证、用户、机器 Token、输入插件、驱动、数据源、元数据、日志和兼容接口；未来 `/api/v1/data` 标注 `x-implementation-status: contract-only`，未标记为已实现。
- 更新 [docs/API_CONTRACT.md](API_CONTRACT.md)、[README.md](../README.md)、[docs/IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md)。

## 2. Review 后修复

### [P1] 最后管理员并发保护

- `UserService.update` 在事务内先通过 `AdminMembershipGuard` 锁定 `system_config` 中由 V2 初始化的稳定行，再锁定目标用户并执行启用的 ADMIN 计数和角色/启停变更。管理员数量检查与移除操作因此共享同一个跨实例数据库串行化边界，未使用单实例 Java 锁，也没有无序锁多个用户行。
- 锁顺序固定为“共享守卫行 → 目标用户行”；新增 `LastAdminConcurrencyTests`，使用两个独立 `UserService`/事务模板实例并发执行，覆盖“两个 ADMIN 互相停用”和“两个 ADMIN 分别降级自己”，断言最多一个成功、失败方为 `LAST_ADMIN`，最终仍有一个启用的 ADMIN。

### [P2] 前端过期 refresh 响应与 Cookie 顺序隔离

- `api.js` 增加 `sessionGeneration`：清理、退出、重新登录时推进代次；refresh 和 `me` 只有在代次未变化时才允许更新会话。
- `refresh`、`login`、`logout`、`change-password` 全部进入同一个 Cookie 写入队列，后一个请求必须等待前一个请求响应完整处理后才发送；登录/退出会先禁止新的 refresh，再等待已有 refresh 完成。
- 并发的登录、退出也经过同一队列；`change-password` 使用跳过自动 refresh 的请求，避免在队列内再次入队造成死锁。
- 切换会话期间，refresh 被拒绝且不会触发清理/跳转；`refreshPromise` 的 finally 使用 Promise 身份比较，旧 refresh 结束时不会清掉新一轮 refreshPromise。
- 新增 `frontend/tests/session-race.test.mjs`（Node 内置测试运行器，无额外依赖），覆盖：
  - logout 等待在途 refresh，再发送；
  - 新账号登录等待在途 refresh，旧响应不覆盖新会话；
  - 并发 login/logout 串行且 logout 获胜；
  - 登录/退出期间禁止发起新 refresh；
  - change-password 等待在途 refresh；
  - change-password 401 不触发嵌套 refresh；
  - 旧 refresh finally 与新一轮 refreshPromise 交错。
- 新增真实浏览器测试 [scripts/verify-step3-browser-cookie-race.mjs](../scripts/verify-step3-browser-cookie-race.mjs)：Node 反向代理在浏览器看到 refresh 响应头之前扣住该响应，验证真实浏览器 Cookie 存储下的顺序，而不是只验证 JS 内存。

### 第 4 步集成边界（记录）

`ApiTokenScopeService` 当前比较请求和 token 中的结构化 catalog/schema/table 名称。第 4 步执行链必须先把授权表与请求表解析到同一个真实物理对象后再核对授权，并使用该物理对象生成 SQL；不能授权检查后改用另一套默认 catalog/schema 执行。该约束已同步记录到 `docs/API_CONTRACT.md` 和 `docs/IMPLEMENTATION_PLAN.md`。

## 3. 测试命令与结果

### 后端全量测试

```powershell
cd backend
.\mvnw.cmd -q test
```

结果（实际执行）：

```text
TOTAL tests=63 failures=0 errors=0 skipped=0
```

包含既有的 Step 1/2 基线测试，以及 Step 3 新增的认证、登录锁定、refresh 竞态/回滚、最后管理员并发、Token 管理/作用域/轮换原子性、Cookie 属性和旧库迁移测试。

### 前端会话竞态测试

```powershell
cd frontend
pnpm test:session
```

结果（实际执行）：`7 tests, 7 pass, 0 fail`。测试使用 Node 内置测试运行器和本地 HTTP 假后端，覆盖 Cookie 写入队列的请求顺序、登录/退出/refresh/change-password 交错以及旧 refresh Promise 清理。

### 前端构建

```powershell
cd frontend
pnpm run build
```

结果（实际执行）：Vite 6.4.6 构建成功，产物写入 `backend/src/main/resources/static`。

### 真实 MySQL 迁移与启动验证

使用隔离 MySQL 8.3.0 临时 schema，未连接生产库，临时 schema 验证后已删除。实际执行：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-mysql-migration.ps1 `
  -ConfigPath <隔离的本地 MySQL 测试配置> -WithAppStartup
```

结果：

```text
empty_schema migrations=2 repeated_migrations=0
upgrade_schema migrations=1+1 repeated_migrations=0 password_preserved=true
app_startup=PASS repeated_startup=PASS second_start_migrations=0
RESULT=PASS
```

本步未新增 V3 迁移；V1/V2 未修改。上述验证同时确认 Step 3 的首次改密/旧密码失效/新密码登录在 MySQL 元数据库上可启动；review 修复后再次执行，结果相同。

### OpenAPI 语法与引用检查

使用 SnakeYAML 解析 `docs/openapi.yaml`，并遍历全部 `$ref` 检查组件引用。未提交临时检查脚本。结果：

```text
YAML_OK
REFS=48 MISSING=0
```

### 前端真实联调

环境：Windows Edge 159.0.4402.55（headless + CDP）、Node 24、后端 jar 运行在 `127.0.0.1:3316`、隔离的 H2 文件元数据库和 H2 目标表 `AI_SCORE`。使用临时 Node/CDP 脚本驱动同一构建产物；脚本位于 `backend/target/step3-ui-e2e.mjs`，未提交。

实际执行结果：

```text
PASS login-page-registration-link-hidden
PASS login-forces-password-change
PASS page-refresh-restores-must-change-session
PASS password-change-and-relogin-required
PASS relogin-with-new-password
PASS page-refresh-restores-admin-session
PASS api-setup-data-source
PASS token-page-opened
PASS token-form-filled (数据源, JSON 插件, AI_SCORE 表)
PASS token-created-one-time-secret
PASS token-list-refreshed
PASS raw-token-cleared-after-dialog-close
PASS logout-returned-to-login
PASS registration-page-disabled
E2E_RESULT=PASS
SUMMARY=14 checks
```

说明：登录后先被强制跳转改密；改密前刷新页面仍能恢复 must-change 会话；改密后旧密码登录失败、新密码登录成功；登录后刷新页面可恢复管理会话；Token 创建弹窗显示一次性明文并在关闭后清空；退出后回到登录页；注册关闭时直达注册页显示“注册未开放”。Cookie 写入队列修复后再次执行，14 项仍通过。

### 真实浏览器 Cookie 顺序测试

脚本：[scripts/verify-step3-browser-cookie-race.mjs](../scripts/verify-step3-browser-cookie-race.mjs)。前提：后端 jar 在 `127.0.0.1:3317` 使用全新隔离元数据库，Edge headless 在 `127.0.0.1:9222` 开启远程调试。脚本在 `127.0.0.1:3316` 启动反向代理，实际承接浏览器静态页面/API，并在转发 `/api/auth/refresh` 响应前将其扣住，确保浏览器尚未处理旧 `Set-Cookie`。

实际执行结果：

```text
PASS browser-login-admin1
PASS old-refresh-in-flight
PASS login-waits-for-refresh
PASS old-refresh-released-before-login - release index 4, login index 5
PASS cookie-switch-survives-page-refresh - browser restored e2e-admin2
PASS old-refresh-in-flight-before-logout
PASS logout-waits-for-refresh
PASS logout-after-refresh-release - release index 10, logout index 11
PASS logout-survives-full-page-reload - protected route redirected to login after reload
E2E_RESULT=PASS
SUMMARY=9 checks
```

该测试验证的是浏览器 Cookie 层：旧账号 refresh 响应延迟期间，新账号登录请求不会发出；释放后登录才发送并覆盖 Cookie，刷新页面恢复新账号。退出场景下 logout 等待在途 refresh，释放后退出请求才发送；完整重载受保护路由仍保持退出。脚本创建的两个 ADMIN 账号和密码均为隔离测试环境的一次性本地数据。

## 4. 已知限制 / 未完成项

- `/api/v1/data`、JSON 输入插件业务解析、工作线程执行链和 JSON 插件读写实现属于后续步骤；本步只提供插件描述/注册表和可复用的 Token 认证/作用域服务。
- endpoint 模板按本步“可选”要求未实现，后续再与配置/管理页面步骤一起补齐。
- 登录失败计数在当前单实例内存中，进程重启后清零；多实例部署需要共享存储方案。
- 调用日志、旧 API Key、驱动和数据源页面是 Step 3 的恢复/基础版，不是第 7 步完整最终页面。
- 完整 UI 流程联调使用临时 CDP 脚本，未提交到仓库；新增的真实浏览器 Cookie 竞态测试脚本已提交到 `scripts/`，轻量 Node 会话竞态测试为 `pnpm test:session`（7 项），未搭建完整前端 E2E 框架。
- 本步未修改 V1/V2 迁移，未部署、未推送远程仓库。
