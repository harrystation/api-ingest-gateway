# V1.2 Step 5 详细执行说明：完整前端与用户手册

状态：**已实现并等待 review**（基线 `faecb0f`；未新增迁移、未改 V1～V8、未提升版本、未推送、未部署、未停止现有预览）。页面、测试、手册、隔离浏览器记录和提交见 [V1_2_STEP5_ACCEPTANCE.md](V1_2_STEP5_ACCEPTANCE.md)。

## 1. 目标与边界

基于本次 Step 4 修复提交，实现 ADMIN 数据源授权、USER 自助 Token、角色路由和完整使用文档。开始前记录 HEAD、status、版本与现有运行进程，保留所有历史提交，不 reset/rebase。

不进入 Step 6，不推送、不部署、不停现有预览，不改生产数据库，不提升版本，不改 V1～V8。隔离实例使用其他端口和临时元数据库，不操作当前 3316 实例。隔离构建只复制源码与构建文件，不复制 data、运行数据库或凭据。

## 2. 接口核对

先阅读 V1_2_AUTHORIZATION_API.md、openapi.yaml 与现有 Controller，列出页面所用 path/method/DTO/分页/错误码，不猜接口。USER 只调用 /api/me 对应接口，不借 ADMIN 接口实现功能。

复用现有请求层、Cookie 写入队列、session generation 与 refresh 合并。写请求不得自动重放。发现后端缺陷分开修复与验证，不为页面放宽权限。

## 3. 导航和角色

ADMIN：“用户与授权”折叠菜单，含“用户管理”和“用户授权”；保留其他管理页面。

USER：仅“我的数据源”“我的 Token”与必要账号操作。路由守卫检查角色，直接输入 ADMIN URL 也拒绝。ADMIN 不调用仅 USER 的 /api/me/**。

首次改密继续优先。退出/换号清理旧数据、能力缓存、弹窗与 Token 明文；慢响应不能覆盖新账号状态。

## 4. ADMIN 数据源配置

增加 CRUD 上限和独立 allowTableInfo；至少一项能力，允许只有 table-info。SELECT 不自动赋予查看结构，查看结构也不赋予 SELECT。

完整加载后才能提交，避免初始空数组覆盖旧权限。按契约更新：省略/null 保留，显式 []/false 收缩；带 version，409 重新加载并提示，不静默覆盖。

提示收缩会影响已有凭据的有效权限。停用是暂停，恢复按当前权限计算，不宣称撤销。

## 5. ADMIN 用户授权

选择 USER、数据源、结构化表范围、CRUD 和独立 table-info。新授权目标仅 USER；历史记录保持可见/只读，不伪造归属。

能力只能勾选数据源当前上限内的值；至少一项，可 table-info-only。表以 catalog/schema/table 标识，不能合并同名不同模式表。元数据错误与空列表分开展示。

展示保存权限和 effective 权限及失效原因；停用/撤销/非当前授权的 effective 为空。展示值不代替后端鉴权。

创建、编辑、撤销、当前/历史列表；编辑/撤销前明确关联 USER Token 将失效，成功展示服务端 userTokensRevoked 数量。重新授权创建新授权，不恢复旧 Token。

version 冲突重新加载，不自动覆盖；保留未提交内容供比较。依契约处理停用 USER 预配置，显示当前未生效。

## 6. USER 我的数据源

仅展示当前可用授权的安全投影：名称、表范围、有效操作和查看结构能力。无 JDBC URL、数据库用户名、密码、驱动路径、连接池配置。

表/列浏览走 /api/me 接口；无 table-info 时关闭列结构入口，但仍可选已授权表创建 CRUD Token。失去授权时刷新数据源，不妨碍清理自己的旧 Token。

## 7. USER 我的 Token

实现分页、详情、创建、编辑、轮换、撤销、单删和批删。删除仅限已撤销项，批量最多 100；失败不伪装局部成功，操作后刷新总数和合法页码。

创建只选择可用数据源、授权表子集、有效操作子集及 table-info/有效期，插件固定 json。owner/user/grant/grantVersion 由服务端决定，不增加可编辑身份字段。

允许 table-info-only，不强制选 CRUD。已撤销不能编辑/轮换；授权失效后仍可撤销/删除自己的已撤销 Token。他人/不存在/归档统一安全 404。

明文只在创建/轮换结果弹窗显示一次，可复制；关闭、离开、换号立即清除。不进 localStorage/sessionStorage、URL、日志、埋点或持久列表。

## 8. ADMIN Token 兼容

保留原功能；显示 ADMIN/USER 归属，分页支持 ownerType/ownerUserId。ADMIN 创建仍是 ADMIN Token，不代建 USER Token。

管理既有 USER Token 时，归属、授权、数据源只读；其余字段按契约。保留撤销后删除、一次性明文规则。批删工具栏与表格保持合理间距。

## 9. table-info 与日志

本步重点是能力配置及使用说明，不扩展 SQL 编辑器/DDL 执行功能。若展示结构只读，不增加新的必需复杂页面。

说明机器 Token 调 POST /api/v1/table-info；includeSample 默认 false，true 需 SELECT，最多 10 行；不存在/无权统一响应。primaryKeys 按 JDBC KEY_SEQ，参考 DDL 不保证完整复建关联对象。

日志包含 TABLE_INFO 筛选，构建包含 Step 4 LogsView 修改；不保存或展示 DDL、样本、Token 等秘密。

## 10. 错误与交互

401 复用会话机制且不自动重放写；403 无权限，不一律清会话；404 统一不存在/不可访问；409 提示冲突并重载；429 遵守 Retry-After，不无限重试；503 显示暂停/不可用。

提供 loading/empty/error、提交禁用、双击保护、分页、慢请求切换保护。权限未加载禁止保存。遵循现有视觉风格，检查窄屏、长表名、长用户名及工具栏间距。

## 11. 中英使用手册

真实流程：ADMIN 建 USER → 配数据源与能力 → 授权用户表/操作 → USER 登录并首次改密 → 自助创建 Token → 业务程序 Bearer 调 /api/v1/data。

提供 Python 和 Java 分批 INSERT 示例，Token 从环境变量读取。说明每批独立事务、跨请求不原子；不确定结果不得无条件重试，requestId 不是完整幂等保证。

补充 table-info 无样本/带样本示例、成功/错误返回、权限交集、授权修改使旧 Token 失效、数据源暂停恢复、明文只一次。端口示例 3316，生产入口依部署使用 HTTPS。截图脱敏。

## 12. 验证矩阵

先运行原 pnpm test:session（7 项不得退化）、pnpm build；增加针对角色、表单与异步状态的必要测试。

真实浏览器在隔离实例验证：
1. ADMIN 原登录/数据源/Token/日志无回归。
2. A/B 两个 USER 首次改密、菜单与直接路由隔离。
3. 数据源仅 INSERT/DELETE 时，下级不能选择 SELECT/UPDATE。
4. A/B 数据与 Token 互不串号；换号无旧明文残留。
5. table-info-only Token 可创建；无 SELECT 样本拒绝；无 table-info CRUD 仍可正常执行。
6. USER Token 真实 INSERT 成功，越权表/操作拒绝且目标无副作用。
7. 授权编辑/撤销和用户停用使旧 Token 失效，恢复不复活旧 Token。
8. 数据源停用暂停，恢复按当前权限生效。
9. 他人 Token ID 安全错误，失权用户仍可清理自己的旧 Token。
10. 轮换、撤销、单删、批删、分页末页回退。
11. 409、元数据失败、慢响应切换、重复提交和会话过期。
12. TABLE_INFO 日志、窄屏与长内容。

记录实际检查结果与脱敏截图，不能只报告构建成功。后端若改动，重跑全量及对应 MySQL 专项。至少一次隔离打包实例浏览器联调，确认嵌入静态资源确实是新版；不停止老实例来验证。

## 13. 交付与停止

清晰提交页面、文档与验收；输出 HEAD、文件、测试、浏览器证据、隔离构建 hash、已知限制和未覆盖项。停在 Step 5 review，不进入 Step 6，不 push、不部署。