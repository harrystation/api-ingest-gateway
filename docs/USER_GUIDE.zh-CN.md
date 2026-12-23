# V1 使用说明

## 1. 启动与准备

运行 JDK17，构建时先在 frontend 执行 pnpm install --frozen-lockfile 和 pnpm run build，再在 backend 执行 .\mvnw.cmd -DskipTests package。启动 java -jar backend/target/ai-ingest-gateway-1.1.0.jar。以 backend 为工作目录启动时，JAR路径改成 target/ai-ingest-gateway-1.1.0.jar；保持工作目录和 APP_STORAGE_ROOT 固定，避免换目录后读取另一份开发H2数据库。

访问 http://127.0.0.1:3316/ 。生产使用MySQL元数据库、持久化驱动目录、独立APP_CRYPTO_KEY与APP_JWT_SECRET及HTTPS，按 DEPLOYMENT.md 配置。元数据库存网关配置，目标数据库存业务数据，二者职责不同。

## 2. 后台配置

1. ADMIN登录；新空库默认admin/admin，首次改密，旧库使用已修改密码。
2. 驱动：选择内置驱动，或上传可信厂商JDBC JAR；上传代码不是沙箱，只允许可信管理员操作。
3. 数据源：选择驱动，填写目标JDBC URL、账号、密码，保存后显式测试连接，浏览真实表列。URL中不要内嵌密码。生产写入优先 REQUIRE_TRANSACTION。
4. 访问Token：绑定该数据源，输入插件选json；允许表选实际catalog/schema/table；只勾选应用需要的操作。明文只显示一次，应立即保存到平台的Secret配置。
5. 应用使用机器Token，不使用后台登录JWT，不把数据库密码传入数据请求。

## 3. CRUD 示例

统一 POST /api/v1/data，请求头 Authorization: Bearer <机器Token>、Content-Type: application/json。

以下假设目标库已存在 demo_records(id整数主键、name文本、score数值)，不是要求由网关建表。

INSERT：
```json
{"operation":"INSERT","table":"demo_records","rows":[{"id":1001,"name":"示例","score":"92.5"}]}
```
SELECT：
```json
{"operation":"SELECT","table":"demo_records","columns":["id","name","score"],"where":[{"column":"id","op":"eq","value":1001}],"limit":100}
```
UPDATE：
```json
{"operation":"UPDATE","table":"demo_records","values":{"score":"95.0"},"where":[{"column":"id","op":"eq","value":1001}]}
```
DELETE（物理删除，先在测试表验证）：
```json
{"operation":"DELETE","table":"demo_records","where":[{"column":"id","op":"eq","value":1001}]}
```

INSERT同批行的字段集合必须一致。UPDATE/DELETE拒绝空where；非空条件仍可能修改多行，不等于单行保护。UPDATE不能改主键或生成列。条件仅支持AND连接的eq/in/isNull/isNotNull；不接受SQL字符串。SELECT须显式指定列，默认100、最多1000行，没有JOIN/排序/分页DSL。

用实际HTTP状态及响应code判断结果；新接口与旧接口code类型不同，不要硬套旧数值code。具体成功和错误schema见 openapi.yaml。requestId只用于追踪，同ID不会去重。

## 4. 平台 demo：通用 HTTP 节点

本demo为业务用户联系ADMIN开通数据接口，不依赖特定平台；下述HTTP节点仅是可选调用方式，完整交付流程见第6节。

流程：输入/业务节点 → 字段整理节点 → HTTP请求节点 → 结果判断。

字段整理节点应产出真正的JSON对象，例如：
```json
{"operation":"INSERT","table":"ai_score_write","rows":[{"user_id":1001,"score":"92.5","summary":"测试数据"}]}
```
该示例沿用项目原来的评分字段；表及列需要先在目标库存在，并在Token允许范围内。按真实类型调整，不上传客户端DDL。

HTTP节点配置：
- 方法：POST。
- URL：https://你的域名/api/v1/data 。本机直接运行平台时，可用 http://127.0.0.1:3316/api/v1/data 。
- Authorization：Bearer 后一个空格，再从平台Secret读取机器Token。
- Content-Type：application/json。
- Body类型选JSON，从字段整理节点绑定整个对象，或逐字段用变量选择器绑定。rows必须是对象数组，不能把整个JSON再次加引号变成字符串；变量是否要引号由平台JSON编辑器决定，务必查看最终预览。
- 超时应覆盖排队及执行预算；默认HTTP异步预算50秒，平台可设置60秒以上，反代建议120秒。只调平台超时不会扩大网关预算。
- 成功分支检查HTTP2xx与响应业务code，失败分支保留requestId/traceId方便查日志。

平台部署在Docker时，127.0.0.1指平台容器自身。Docker Desktop可使用可达的宿主机入口（通常host.docker.internal）；Linux需配置host-gateway或同一Docker网络中的服务名。服务器平台调用应使用可达域名/内网地址。若网关只监听127.0.0.1，容器无法通过宿主机网卡直连，应走反向代理或调整受控监听/网络，而非无条件开放公网3316。

不要自动重试INSERT/UPDATE/DELETE：requestId没有幂等保证；504/提交结果不确定时可能已写入，先核对目标库和日志。429遵循Retry-After，并按业务可重试策略处理。

### 旧demo仍使用 /api/insert 时

旧接口要求独立的旧API Key，不是把机器Token放到X-API-Key中：
```http
POST /api/insert
X-API-Key: <旧API Key>
Content-Type: application/json
```
```json
{"table":"ai_score_write","insert_data":[{"user_id":1001,"score":92.5,"summary":"测试数据"}]}
```
旧成功code是数值0。新接入优先使用/api/v1/data；迁移时要一起修改请求头、operation/rows结构及响应判断。

## 5. 常见问题与边界

401：核对机器Token、撤销/轮换/过期状态。403：核对允许操作、物理表与数据源。415：确认JSON Content-Type。422：核对字段类型、事务能力或不支持的功能。429：看Retry-After及运行状态。504：检查锁等待/执行预算，不据此认定回滚。

默认全局10、单源5，每实例生效；不加JVM表锁，正确性依赖数据库事务、唯一约束和条件更新。账号移除采用停用，不提供物理删除。注册默认关闭。备份元数据库、驱动目录并保管解密密钥；密钥丢失无法解密已有连接密码。

## 6. 业务用户接入 demo（ADMIN交付流程）

1. 业务用户提供目标库、已存在的表、列类型、预计批量与所需操作。ADMIN创建USER账号；这仅用于后台登录身份，不自动授予管理权限。
2. ADMIN配置并测试数据源，创建绑定json插件、具体物理表和INSERT操作的机器Token。
3. ADMIN通过安全渠道单独交付Token、网关地址、表名、字段说明。Token并非绑定到该USER的应用成员授权；V1没有应用/成员模型。USER账号和机器Token是两条独立身份链。
4. 用户无需先登录拿JWT，直接用机器Token调用POST /api/v1/data。ADMIN可在调用日志按requestId/traceId核对。

### 多数据如何分批写入

这里是调用端分批，不是网关提供分页写入接口。建议先每批100行，按请求字节上限进一步减小；每批字段集合相同。硬上限以实际设置为准，不应把1000行上限当作推荐批量。每批独立事务，前几批成功后后续批失败，前几批不会回滚。默认REQUIRE_TRANSACTION；非事务模式不允许多行INSERT。

示例读JSONL文件，每行一个完整对象，顺序发送每100行一批，不自动重试。Python使用标准库，无第三方依赖；Java使用JDK17标准HttpClient，无第三方依赖，生产可换为自己的JSON序列化库。示例文件见 ../examples/。

配置环境变量：GATEWAY_URL为服务根地址，例如https://gateway.example.com；GATEWAY_TOKEN通过Secret注入；GATEWAY_TABLE=ai_score_write。不要把Token提交Git或粘到日志里。

```sh
python examples/batch_insert.py examples/rows.jsonl
java examples/BatchInsert.java examples/rows.jsonl
```

超时、连接断开、提交不确定必须先核对，不能重新发送整个文件。需要续传时由调用方记录已确认成功的批次/业务主键；requestId不负责幂等。示例不是可自动恢复的导入工具。

### 返回值

成功HTTP200示例（表名大小写由真实元数据决定）：
```json
{"code":"OK","message":"ok","traceId":"trace-example","requestId":"batch-example","data":{"operation":"INSERT","table":"ai_score_write","inputRows":2,"affectedRows":2,"affectedRowsReliable":true,"transactional":true}}
```

| 字段 | 含义 |
|---|---|
| code/message | 新接口成功为字符串OK及说明 |
| traceId | 服务端追踪标识 |
| requestId | 调用方批次追踪ID；不去重 |
| data.operation/table | 操作及真实目标表 |
| data.inputRows | INSERT输入行数 |
| data.affectedRows | 影响行数；驱动无法可靠报告时可以为null |
| data.affectedRowsReliable | 行数是否可靠 |
| data.transactional | 本次是否按事务执行；不是跨多个请求的事务 |
| data.rows/returnedRows/truncated | SELECT结果数组、返回行数、是否还有超出limit的记录 |

UPDATE/DELETE返回operation/table/affectedRows/affectedRowsReliable/transactional，0行也可能成功。

错误字段为code/message/traceId/requestId/sqlState/vendorCode/details；不适用的空字段可省略，不返回完整SQL、连接串、密码或堆栈。

| HTTP | 代表性code/处理 |
|---|---|
| 400 | VALIDATION_ERROR、WHERE_REQUIRED等：修正请求 |
| 401/403 | 认证失败/权限不足：核对Token和作用域，具体code以实际响应为准 |
| 409 | TARGET_CONSTRAINT_VIOLATION、TARGET_DEADLOCK、TOKEN_CONFIG_CHANGED：核对约束/冲突/配置 |
| 413/415 | 请求体过大/媒体类型错误 |
| 422 | TRANSACTION_UNSUPPORTED、ATOMIC_BATCH_UNSUPPORTED、CAPABILITY_UNSUPPORTED等 |
| 429 | DATA_QUEUE_FULL、DATA_QUEUE_TIMEOUT等：查看Retry-After |
| 503 | DATASOURCE_UNAVAILABLE、CONNECTION_POOL_TIMEOUT、SERVICE_DRAINING、TARGET_RESULT_UNCERTAIN |
| 504 | TARGET_LOCK_TIMEOUT、TARGET_TIMEOUT：写入结果不能一概认定回滚 |
| 500/502 | INTERNAL_ERROR/TARGET_SQL_ERROR等：保留traceId联系ADMIN |

错误示例：
```json
{"code":"TARGET_CONSTRAINT_VIOLATION","message":"目标数据库约束冲突","traceId":"trace-example","requestId":"batch-example","sqlState":"23000","vendorCode":1062}
```

## v1.1.0 Token 列表整理

默认显示有效Token（启用、未撤销且未过期），状态可切换为已撤销/全部。分页API仍兼容原enabled/revoked参数，可与status叠加；页面仅保留统一状态筛选。

有效Token先撤销，已撤销Token可点击删除；支持勾选后批量删除（最多100个）。确认提示“从列表移除，历史调用和审计记录仍保留”。删除不可恢复，不会重新启用Token，不自动删除撤销满30天的数据，也不增加保留按钮。

这是软删除：V6新增api_token_archive归档标记，原Token、调用日志及审计关联仍保留。因此历史Token关联的数据源删除限制也保持不变。删除成功审计与标记同事务；批量按ID排序加数据库行锁，任何一项非已撤销/不存在均整批回滚。已删除Token详情/编辑/轮换不可用，认证继续拒绝已撤销凭据。

新增ADMIN接口：POST /api/admin/tokens/{id}/delete；批量POST /api/admin/tokens/delete，body为{"ids":[1,2]}。原DELETE /api/admin/tokens/{id}仍表示撤销，保持兼容。分页增加status=active/revoked/all；省略status保持旧API行为，页面默认active。已删除项在全部和旧数组列表中均不显示。

升级前备份元数据库和驱动目录，首次启动自动执行V6。V1.0.0标签保留，V1.1.0使用schema V6；回退旧程序前须验证迁移版本兼容，按既有回退文档恢复对应备份，不直接让旧Flyway运行在V6上。
