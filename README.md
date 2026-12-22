# ai-ingest-gateway

Receives JSON data from an AI platform HTTP node and writes it to configured JDBC data sources.

> 正在按 V1.1 蓝图分步重构。第 1-4 步已完成 review；第 5 步已实现 JSON 的 INSERT/SELECT/UPDATE/DELETE 基础 CRUD，等待 review。第 6 步的排队超时、取消和完整并发控制尚未实现。

实施基线（V1.1，含 token 绑定输入插件、工作线程解析、两层并发和非事务写入策略）见 [docs/ARCHITECTURE_BLUEPRINT.md](docs/ARCHITECTURE_BLUEPRINT.md)；8 步实施节奏见 [docs/IMPLEMENTATION_PLAN.md](docs/IMPLEMENTATION_PLAN.md)；第 1 步冻结接口见 [docs/API_CONTRACT.md](docs/API_CONTRACT.md)；管理员认证与 Token 接口见 [docs/openapi.yaml](docs/openapi.yaml)；第 2 步驱动/数据源管理接口见 [docs/DRIVER_DATASOURCE_API.md](docs/DRIVER_DATASOURCE_API.md)；真实 MySQL 迁移验证记录见 [docs/MYSQL_MIGRATION_VERIFICATION.md](docs/MYSQL_MIGRATION_VERIFICATION.md)，可重复执行脚本为 [scripts/verify-mysql-migration.ps1](scripts/verify-mysql-migration.ps1)；第 4 步交付记录见 [docs/STEP4_ACCEPTANCE.md](docs/STEP4_ACCEPTANCE.md)，review 修复见 [docs/STEP4_REVIEW_FIXES.md](docs/STEP4_REVIEW_FIXES.md)，第 5 步交付记录见 [docs/STEP5_ACCEPTANCE.md](docs/STEP5_ACCEPTANCE.md)。

AI 平台前置节点负责字段映射、取值和格式化；本服务不做字段映射，只负责校验、转换和参数化 SQL。

## 当前功能

- 管理端 JWT access token + HttpOnly refresh cookie 会话；首次登录强制改密；登录失败锁定
- 注册开关、管理员用户管理、改密/重置密码/停用后的会话失效
- JDBC 驱动上传/管理；数据源 CRUD、连接测试、真实表列元数据
- 机器 Token 管理：数据源/输入插件/允许表/允许操作绑定，创建/编辑/撤销/轮换
- 机器 Token 数据 API：`POST /api/v1/data` 的 JSON + INSERT/SELECT/UPDATE/DELETE；有界执行池 + `DeferredResult`；真实物理表授权；事务策略与 `data_call_log`
- 旧 API Key 管理和 `POST /api/insert` 兼容（共享执行池、授权、元数据解析和事务策略）
- 调用日志
- Vue 3 管理端：登录、注册、首次改密、数据源、驱动、访问 Token、旧 API Key、调用日志

## 写入接口

### 机器 Token：`POST /api/v1/data`（第 5 步，完整基础 CRUD）

```http
POST /api/v1/data
Authorization: Bearer <machine-token>
Content-Type: application/json

{
  "requestId": "run-20261222-0001",
  "operation": "INSERT",
  "table": "ai_score_write",
  "rows": [
    {"user_id": 1001, "score": "92.5", "summary": "测试数据"}
  ]
}
```

- Token 绑定数据源、输入插件、允许表和允许操作；允许表与请求表按目标驱动的大小写规则解析到同一个真实物理对象后，才用该对象生成 SQL。
- JSON 解析、元数据/表授权和 SQL 执行在工作线程完成；请求线程只做 Token/Content-Type 初检和按字节有界的请求体读取，响应通过 `DeferredResult` 完成。
- 支持 `INSERT`/`SELECT`/`UPDATE`/`DELETE`；`SELECT` 显式列出 columns，limit 默认 100、最大 1000，读取 `limit+1` 判断 `truncated`；`UPDATE`/`DELETE` 必须有非空 where，主键列和生成列不可更新。
- where 只支持 AND 数组及 `eq`/`in`/`isNull`/`isNotNull`；最多 20 个条件，单个 in 最多 100 个值，where 绑定参数最多 500。
- INSERT 同请求各行字段集合必须一致；未知列、生成列/自增列、缺失必填列和类型不匹配会被拒绝；`UPDATE` 主键/生成列和未知列会被拒绝；条件与更新值全部参数化绑定。
- `SELECT` 结果显式转换类型：BIGINT、DECIMAL/NUMERIC 返回字符串；二进制、LOB 和复杂类型返回 422；文本列按字符流有界读取，行与最终响应按 JSON 字节有界计数，超过 `data.select.max-response-bytes` 返回 422 `RESPONSE_TOO_LARGE`，不输出半截 JSON。应用预算不保证 JDBC 驱动内部预取/缓冲内存。
- 有界执行池默认最大并发 10、等待队列 100；队列满返回 429 `DATA_QUEUE_FULL` 和 `Retry-After`。异步超时、错误和完成回调可取消未开始任务；独立排队超时、单源并发限制、接收/排队内存预算和优雅停机在第 6 步补齐。

### 旧兼容：`POST /api/insert`

```http
POST /api/insert
X-API-Key: <key>
Content-Type: application/json

{
  "requestId": "run-20261221-0001",
  "table": "ai_score_write",
  "insert_data": [
    {"user_id": 1001, "score": 92.5, "summary": "测试数据"}
  ]
}
```

成功响应：

```json
{"code":0,"message":"ok","requestId":"run-20261221-0001","table":"AI_SCORE_WRITE","rows":1,"affected":1}
```

- `insert_data` 支持对象（单行）和数组（多行）；一次最多 1000 行。
- JSON 的 key 就是目标表的列名；列名会按目标表元数据做大小写不敏感匹配，未知列返回 400。
- 表必须在 API Key 的允许表清单里，否则返回 403。
- API Key 通过 `X-API-Key` 请求头传递。
- 目标表名、列名经校验和引用，值全部参数化绑定；不执行任意 SQL 字符串或 SQL 模板。
- 同一请求的写入在一个事务内完成（数据源显式配置 `ALLOW_NON_TRANSACTIONAL` 时，单行 INSERT 响应和日志标记 `transactional:false`；多行 INSERT 返回 422 `ATOMIC_BATCH_UNSUPPORTED`）。
- `requestId` 不传时自动生成；调用日志会记录它。

错误响应统一为：

```json
{"code":400,"message":"错误原因"}
```

## 管理端

启动后端后直接访问 `http://127.0.0.1:3316/`。

本地默认管理员：

- 用户名：`admin`
- 密码：`admin`

首次登录会被要求修改密码。默认值只用于开发；生产环境请通过环境变量覆盖：

- `APP_ADMIN_USERNAME`
- `APP_ADMIN_PASSWORD`
- `APP_CRYPTO_KEY`：AES-256 key 的 Base64，必须 32 字节；数据库里的数据源密码用 AES-GCM 加密。
- `APP_JWT_SECRET`：至少 32 字节的 Base64 密钥。
- `APP_COOKIE_SECURE=true`：生产 HTTPS 环境启用 Secure Cookie。

登录接口使用 JSON 请求；access token 由前端保存在内存中并通过 `Authorization: Bearer` 发送。refresh token 是 HttpOnly Cookie，`/api/auth/refresh` 与 `/api/auth/logout` 需要 Origin 和 CSRF 校验。完整接口契约见 [docs/openapi.yaml](docs/openapi.yaml)。

管理员 API 概要（除登录/注册/公开配置/刷新外，需要管理员 access token）：

| 方法与路径 | 作用 |
|---|---|
| `POST /api/auth/login` | JSON 登录，设置 refresh/CSRF Cookie |
| `POST /api/auth/refresh` | 轮换 refresh token，签发新 access token |
| `POST /api/auth/logout` | 撤销当前 refresh family，清除 Cookie |
| `GET /api/auth/me` / `POST /api/auth/change-password` | 当前用户 / 改密 |
| `GET /api/auth/public-config` / `POST /api/auth/register` | 注册开关 / 注册 |
| `/api/admin/users/**` | 用户列表、创建、角色/启停、重置密码 |
| `/api/admin/tokens/**` | 机器 Token 列表、创建、编辑、撤销、轮换 |
| `/api/admin/input-plugins` | 已安装输入插件列表 |
| `/api/admin/jdbc-drivers/**` | 驱动列表、上传、启停、删除 |
| `/api/admin/datasources/**` | 数据源 CRUD、连接测试、表列元数据 |
| `/api/admin/api-keys/**` | 旧 API Key 兼容接口 |
| `/api/admin/logs` | 旧 INSERT 调用日志 |

## 技术栈

- Java 17
- Spring Boot 4.2.1
- Maven（项目带 Maven Wrapper，IDEA 也可以使用自带 Maven）
- Spring MVC 拦截器、Spring Security Crypto、Nimbus JOSE+JWT
- Spring JDBC、HikariCP、Flyway
- H2（本地元数据库）/ MySQL（生产元数据库）
- Vue 3 + Vite + Element Plus（管理端）

## 本地运行

后端使用 H2 文件元数据库，默认位置 `backend/data/ingest-meta.mv.db`，服务端口 `3316`。

在 IDEA 中打开项目根目录，等待 Maven 导入，运行 `AiIngestGatewayApplication`；或者在终端执行：

```powershell
cd backend
.\mvnw.cmd spring-boot:run
```

前端已经构建进 `backend/src/main/resources/static`，后端启动后可直接访问 `http://127.0.0.1:3316/`。

前端开发模式（需要 Node.js / pnpm）：

```powershell
cd frontend
pnpm install
pnpm dev
```

Vite 开发服务器会把 `/api` 代理到 `http://127.0.0.1:3316`。重新构建前端：

```powershell
pnpm build
```

构建产物会写入 `backend/src/main/resources/static`。

## 本地测试数据

本地测试可配置一个 H2 目标库，例如：

```powershell
cd backend
$h2 = "$env:USERPROFILE\.m2\repository\com\h2database\h2\2.5.252\h2-2.5.252.jar"
java -cp $h2 org.h2.tools.Shell ^
  -url "jdbc:h2:file:./data/target-demo;MODE=MySQL;DB_CLOSE_ON_EXIT=FALSE" ^
  -user sa ^
  -sql "CREATE TABLE AI_SCORE_WRITE (ID BIGINT AUTO_INCREMENT PRIMARY KEY, REQUEST_ID VARCHAR(128), USER_ID BIGINT, SCORE DECIMAL(10,2), SUMMARY VARCHAR(2000), CREATED_AT TIMESTAMP DEFAULT CURRENT_TIMESTAMP)"
```

然后在后台配置 H2 数据源（JDBC URL 用上面的 URL，用户名 `sa`，密码留空）；创建旧 API Key 后可调用 `POST /api/insert`，或在 Token 页面选择 `AI_SCORE_WRITE` 创建机器 Token 后调用 `POST /api/v1/data`。第 5 步已实现机器 Token 的 JSON 基础 CRUD。

## 当前限制

- 第 5 步实现 JSON + 基础 CRUD；不支持分页、排序、聚合、JOIN、复杂 DSL 或字段级权限，这些属于后续计划或专门设计。
- 执行池当前只做任务数容量拒绝；独立排队超时、执行中取消、单源并发限制、接收/排队内存预算和优雅停机在第 6 步补齐。元数据当前每次按真实 JDBC 元数据解析，缓存尚未接入。
- 调用日志、驱动、数据源页面为第 3 步恢复/基础版；完整后台页面、设置、审计和清理任务在第 7 步。
- 登录失败计数在当前单实例内存中，进程重启后清零；多实例部署需要共享存储方案。
- endpoint 模板 CRUD 尚未实现；机器 Token 当前直接配置数据源、插件、允许表和操作。
- 管理端前端已恢复基本认证、改密、数据源、驱动、Token 管理；不是第 7 步的完整最终页面。
- 生产元数据库计划切 MySQL；迁移脚本按 MySQL 兼容写法维护，真实 MySQL 验证见文档。
