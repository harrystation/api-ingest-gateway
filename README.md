# ai-ingest-gateway

Receives JSON data from an AI platform HTTP node and writes it to configured JDBC data sources.

AI 平台前置节点负责字段映射、取值和格式化；本服务不做字段映射，只负责校验、转换和参数化 INSERT。

## 约定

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

- `insert_data` 支持对象（单行）和数组（多行）。
- 列名直接取 JSON 的 key，必须存在于目标表。
- API Key 绑定数据源，目标表必须在允许表清单中。
- 目标表名、列名经校验后引用，值全部参数化写入。
- 只支持 INSERT；不执行任意 SQL 字符串或 SQL 模板。

## 后台功能（开发中）

- 管理员登录
- 数据源（JDBC）配置与连接测试
- API Key 管理（绑定数据源、允许写入的表）
- 调用日志

## 技术栈

- Java 17
- Spring Boot 4.2.1
- Maven
- Spring Security（管理员会话登录）
- Spring JDBC、HikariCP、Flyway
- H2（本地元数据库）/ MySQL（生产元数据库）
- Vue 3 + Vite + Element Plus（管理端，开发中）

## 本地运行

先准备 JDK 17（本机路径 `D:\code\jdk-17`），然后：

```powershell
cd backend
.\mvnw.cmd spring-boot:run
```

也可以在 IntelliJ IDEA 中打开项目根目录，等待 Maven 导入后运行 `AiIngestGatewayApplication`。

本地元数据库为 H2 文件，默认在 `backend/data/ingest-meta.mv.db`，服务端口为 `8999`。

## 目录

```
backend/    Spring Boot 服务
frontend/   Vue 3 管理端（尚未创建）
```

当前状态：脚手架和初始元数据表结构，业务接口随后逐步实现。
