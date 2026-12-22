# ai-ingest-gateway

Receives JSON data from an AI platform HTTP node and writes it to configured JDBC data sources.

> 正在按 V1.1 蓝图重构：后端认证已切换为 Spring 拦截器 + JWT，V2 元数据库迁移已加入；旧 Session 管理页面正在迁移到 token 登录和新接口，文档与页面随后更新。

实施基线（V1.1，含 token 绑定输入插件、工作线程解析、两层并发和非事务写入策略）见 [docs/ARCHITECTURE_BLUEPRINT.md](docs/ARCHITECTURE_BLUEPRINT.md)；8 步实施节奏见 [docs/IMPLEMENTATION_PLAN.md](docs/IMPLEMENTATION_PLAN.md)；第 1 步冻结接口见 [docs/API_CONTRACT.md](docs/API_CONTRACT.md)；第 2 步驱动/数据源管理接口见 [docs/DRIVER_DATASOURCE_API.md](docs/DRIVER_DATASOURCE_API.md)；真实 MySQL 迁移验证记录见 [docs/MYSQL_MIGRATION_VERIFICATION.md](docs/MYSQL_MIGRATION_VERIFICATION.md)，可重复执行脚本为 [scripts/verify-mysql-migration.ps1](scripts/verify-mysql-migration.ps1)。

AI 平台前置节点负责字段映射、取值和格式化；本服务不做字段映射，只负责校验、转换和参数化 INSERT。

## 当前功能

- 管理员登录（Session）
- JDBC 数据源配置、连接测试、读取目标表清单
- API Key 管理：绑定数据源和允许写入的表
- `POST /api/insert`：接收结构化 `insert_data`，写入目标库
- 调用日志
- Vue 3 管理端：登录、数据源、API Key、调用日志

## 写入约定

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
- 同一请求的写入在一个事务内完成；当前只支持 INSERT。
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

默认值只用于开发。生产环境请通过环境变量覆盖：

- `APP_ADMIN_USERNAME`
- `APP_ADMIN_PASSWORD`
- `APP_CRYPTO_KEY`：AES-256 key 的 Base64，必须 32 字节；数据库里的数据源密码用 AES-GCM 加密。

管理员 API（需要登录 Session）：

| 方法与路径 | 作用 |
|---|---|
| `POST /api/auth/login` | 表单登录，`username` / `password` |
| `POST /api/auth/logout` | 退出 |
| `GET /api/auth/me` | 当前用户 |
| `GET /api/admin/datasources` | 数据源列表 |
| `POST /api/admin/datasources` | 新增数据源 |
| `PUT /api/admin/datasources/{id}` | 修改数据源；密码留空表示不修改 |
| `DELETE /api/admin/datasources/{id}` | 删除数据源 |
| `POST /api/admin/datasources/test` | 测试连接 |
| `GET /api/admin/datasources/{id}/tables` | 读取目标库表清单 |
| `GET /api/admin/api-keys` | API Key 列表（只返回前缀） |
| `POST /api/admin/api-keys` | 创建 API Key，明文 key 只返回一次 |
| `PUT /api/admin/api-keys/{id}` | 修改名称、允许表、启用状态 |
| `DELETE /api/admin/api-keys/{id}` | 删除 API Key |
| `GET /api/admin/logs?limit=100` | 调用日志 |

## 技术栈

- Java 17
- Spring Boot 4.2.1
- Maven（项目带 Maven Wrapper，IDEA 也可以使用自带 Maven）
- Spring Security（管理员 Session 登录）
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

然后在后台配置 H2 数据源（JDBC URL 用上面的 URL，用户名 `sa`，密码留空），读取表清单，创建 API Key 并调用 `POST /api/insert`。

## 当前限制

- 只有 INSERT，没有 UPDATE / UPSERT / DELETE。
- 没有请求幂等表；平台重试可能产生重复写入，当前只能用日志排查。
- 写入是同步的；大事务或慢目标库需要设置足够超时，后续可改异步。
- 管理端没有多用户/RBAC，只有一个管理员账号。
- `/api/**` 的 CSRF 校验被关闭，便于 SPA 调用；公网部署前应补 CSRF 或改成令牌方案。
- 生产元数据库计划切 MySQL；当前 DDL 按 MySQL 兼容写法维护。
