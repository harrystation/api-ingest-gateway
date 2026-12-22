# Step 5 Review P1 修复记录

日期：2026-12-22

## 问题

静态 review 指出 SELECT 查询大小保护虽然最终不返回超限结果，但会先通过 `getString()` 完整读取文本字段，再序列化整行/最终响应字节数组。一个超大文本字段仍可能在返回 `RESPONSE_TOO_LARGE` 前耗尽堆内存。修复目标是把“最终拒绝”改为“读取与序列化有界”。

## 修复内容

### 文本字段有界读取

- `SelectValueConverter` 不再对文本类型调用 `getString()`；文本类型由 `BoundedJsonTextReader` 通过 `ResultSet.getCharacterStream()` 读取。
- 读取以字符块进行；每块使用 Jackson `JsonStringEncoder` 产生与接口 JSON 一致的转义序列，按转义后字符的实际 UTF-8 字节数计入预算；超限立即抛出 `RESPONSE_TOO_LARGE`，不继续读取剩余内容。
- 中文、转义字符、控制字符和代理对按实际 JSON 字节计算；不按列声明长度估算。
- 读取器、结果集、PreparedStatement 使用 try-with-resources；错误路径同样释放。

### 行与最终响应有界计数

- 新增 `ResponseBudget`，SELECT 在读取时逐项扣减：rows 数组括号、行分隔逗号、对象花括号、列名 JSON 字节、冒号、文本值字节以及非文本值字节。
- 非文本值也通过 Jackson 写向有上限的计数 sink，不再调用 `writeValueAsBytes` 生成任意大小数组。
- `ResponseSizeGuard` 对最终统一响应使用带上限的 `OutputStream` 计数；超过 `data.select.max-response-bytes` 立即中止并返回完整的 422 `RESPONSE_TOO_LARGE` JSON 错误。
- 多个正常行累计超限与单个超大文本字段超限使用同一预算路径。

### JDBC 驱动预取边界

应用限额只约束网关实际读取、转义、保留和序列化输出的字符/JSON 字节；JDBC 驱动仍可能按自身 fetch/buffer 策略预取行或字段到驱动内部缓冲。`setFetchSize` 只是提示，不能保证驱动内部峰值内存也受 `data.select.max-response-bytes` 控制。该边界已写入 `SelectSqlExecutor` 注释和 `docs/API_CONTRACT.md`，不宣称应用限额完全限制驱动内部内存。

## 回归验证

- `BoundedJsonTests`：4 项。与 ObjectMapper 对比中文、引号、反斜杠、换行、控制字符、emoji、U+2028 的实际 JSON 字节；大文本流只读取有限内容即拒绝且关闭 reader；精确预算边界；计数 sink 限流。
- `SelectSqlExecutorTests`：1 项。超大文本读取失败时关闭 ResultSet、PreparedStatement 和字符 reader。
- `DataCrudTests`：18 项。新增多个正常行累计超限、最终响应预算、小池连接释放复验；原有超大文本、类型转换、CRUD、事务和授权用例继续通过。
- 实际 H2 全量测试：`122 tests, 0 failures, 0 errors, 0 skipped`。
- 真实 MySQL 复验：Step 4 IT `1/0/0/0`，Step 5 CRUD IT `1/0/0/0`；临时 schema 已删除。
- `mvnw.cmd -q -DskipTests package`：退出码 0；`git diff --check`：退出码 0。

本修复不扩大到第 6 步：公平调度、独立排队超时、内存总预算、执行中取消、动态调整和优雅停机仍留给第 6 步。
