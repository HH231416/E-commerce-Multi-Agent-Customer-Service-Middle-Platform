# Java 全栈运行与验收手册

更新日期：2026-12-02。适用于 Java 中台 `2.0.0`。旧 Python 原型继续保留，正常启动新平台无需运行它。

2026-12-03 新增 Java 自有商城，继续使用本手册的同一套启动命令。新增买家商城、购物车/地址/结算、订单收银台和后台商品库存、订单履约、支付退款页面，详见 [商城实现与支付契约](JAVA_MALL_IMPLEMENTATION.md)。

## 1. 交付范围

已实现 Vue 买家服务、人工工作台、售后、工单、知识、运行追溯、质量与配置页面，以及 Java 业务后端。默认业务沙箱提供两个商家组织、两个同租户店铺和六个账号，所有退款执行均为明确标识的模拟。

本次真实组件验证使用 Java 21、PostgreSQL 16、Redis 7.4、Milvus 2.6.3。对话模型协议与 Embedding 使用本地协议桩验证，没有复用旧 `.env` 中的凭据，没有产生真实支付、物流或模型语义质量验收。

实际状态与未完成功能见 [能力台账](JAVA_CAPABILITY_LEDGER.md)。

## 2. 开发环境

| 组件 | 当前基线 |
|---|---|
| Java | 21；本工作区独立工具链位于 `.runtime/tools/jdk-21.0.13.1+2`，不提交 Git |
| Maven | 3.8.8 或以上 |
| Node.js | 22 或以上；本次使用 24 |
| 前端 | Vue 3、TypeScript、Vite、Pinia、按需 Element Plus、ECharts |
| 后端 | Spring Boot 4.1.0、Spring AI 2.0.0、Spring Security、Spring JDBC、Flyway |
| 本地数据库 | H2 文件库；正式持久化目标为 PostgreSQL |

实现选择说明：当前使用 Spring JDBC 与明确 SQL 管理事务、条件更新和数据库锁，没有同时引入 MyBatis-Plus。该选择减少持久化框架依赖，保留后续替换空间。

## 3. 本机启动

项目根目录执行：

```powershell
.\scripts\backend.ps1 -Action run
```

脚本会进入 `backend/`，因此默认文件数据库和文档目录位于 `backend/data/`，API 默认监听 8080。首次启动可选择通过 `SANDBOX_PASSWORD` 设置自己的沙箱密码；没有设置时使用随机密码，保存在 `backend/data/sandbox-access.txt`，不写入源码和日志。已经初始化的数据不会随重启重建或自动改密码。

另开终端执行：

```powershell
cd frontend
npm.cmd ci
npm.cmd run dev
```

访问 [前端入口](http://localhost:5173)。Vite 默认将 `/api` 代理到 Java 8080；需要另一个端口时，在启动前设置 `VITE_PROXY_TARGET`，不需要开放宽泛跨域。

| 账号 | 角色及用途 |
|---|---|
| buyer | 买家，可访问两家青禾店铺，但每次请求只在当前授权店铺中执行 |
| buyer2 | 同租户另一买家，用于验证订单和会话归属隔离 |
| support / support2 | 客服坐席，用于并发抢单、回复和转派 |
| admin | 服务主管，负责售后审核、知识发布与系统配置 |
| outsider | 另一商家买家，用于跨租户隔离验证 |

买家和坐席分别使用不同浏览器配置或无痕窗口登录。登录 Cookie 为 HttpOnly，写接口需 CSRF；不能在同一个 Cookie 会话内同时扮演两个账号。

## 4. 演示路径

1. `buyer` 新建会话，输入“查询订单 EC10001 的物流”，观察确定性查询和持久处理进度。
2. 点击联系人工，`support` 打开工作台上线并接待会话，然后回复。买家会持续收到人工消息，旧 AI 运行不能继续提交回复或草案。
3. 在工作台明确交还 AI。买家从订单卡申请未发货取消，填写原因并核对确认卡，点击本人确认。
4. `admin` 在售后中心核对申请、填写说明并审核通过。沙箱异步模拟受理与退款完成；这不产生真实资金变动。
5. 已签收订单 `EC10003` 的退货路径，在审核通过后等待退件核验。主管确认收件后才生成模拟执行命令。
6. 知识中心新建或上传文档，先审核，再构建候选版本并激活。立即撤回会停止该文档参与新检索，不等待索引清理。
7. 运行追溯中查看状态、事件、工具与模型请求；质量页面运行内置规则契约回归。该报告是固定规则检查，不是盲测或真实模型成绩。
8. 使用顶部店铺选择切换已授权店铺，查看独立会话和订单。任意店铺 ID 不构成授权凭据。

订单示例：`EC10001` 未发货，`EC10002` 运输中，`EC10003` 签收两天，`EC10004` 属于另一买家。`OTHER001` 属于另一租户。

## 5. 开启 PostgreSQL 与 Redis

数据库变量：

```text
DATABASE_URL=jdbc:postgresql://数据库地址:5432/support
DATABASE_USER=服务账号
DATABASE_PASSWORD=由秘密管理提供
```

仅在独立开发或沙箱数据库使用 `sandbox` profile；它会初始化演示数据。生产 profile 不创建演示买家和订单。

启用 Redis：设置 `REDIS_ENABLED=true` 和 `REDIS_URL`。启用后保存共享登录会话并提供模型限频；Redis 不可用时不能假装仍然保障付费调用配额。未启用时使用 Servlet 本机会话与本机模型并发限制，只适合单实例沙箱验证。

Redis 的共享身份状态不等于已完成整套多实例生产验收。当前登录失败计数、连接上限和部分运行并发仍是本机范围。

## 6. 开启真实模型与 Milvus

仅通过独立环境变量或秘密管理配置，不读取旧 Python `.env`：

```text
MODEL_ENABLED=true
MODEL_BASE_URL=供应商的 OpenAI 兼容根地址，例如 https://api.openai.com/v1
MODEL_API_KEY=由秘密管理提供
MODEL_NAME=所选对话模型标识
KNOWLEDGE_MODE=milvus
MILVUS_URI=http://milvus:19530
MILVUS_TOKEN=按服务认证要求设置
EMBEDDING_MODEL=所选向量模型标识
EMBEDDING_DIMENSIONS=实际输出维度
```

Spring AI 2 使用的兼容根地址包含 `/v1` 或供应商对应路径；不要沿用旧版本自动追加路径的假设。当前 Chat 与 Embedding 共用兼容服务地址和凭据，不宣称已支持任意供应商组合。

知识中心需要构建一个真实 Milvus release 并激活；原本 `local` 的初始版本不能作为 Milvus 版本直接查询。Milvus 索引包括中文分析器、稠密向量、原生 BM25 稀疏向量与 RRF。可选独立 Reranker：配置 `RERANK_ENABLED`、`RERANK_URL`、`RERANK_API_KEY`、`RERANK_MODEL`、`RERANK_FORMAT=standard|dashscope`；阈值为 `RERANK_MINIMUM_SCORE`，失败策略 `RERANK_FAIL_OPEN`。降级带明确标记和失败台账，真实语义阈值仍需标注评测。

商品 Agent 和售后 Agent 使用有界工具循环；模型不可调用确认、审核或退款执行接口。当前路由优先使用规则，未实现完整模型 Planner；每轮最多三轮领域模型交互、总计最多六次对话模型尝试。SDK 内部重试关闭，模型请求用量缺失时保留未知值。

## 7. Docker 部署

`deploy/.env.example` 是独立模板，复制为 `deploy/.env` 后设置密码，不使用项目根目录已有 `.env`。

```powershell
docker compose --env-file deploy/.env -f deploy/compose.yml up --build -d
```

访问 [容器入口](http://localhost:8088)。配置默认绑定回环地址，后端与数据库不暴露主机端口。此配置仍是业务沙箱。

需要 Milvus 时：

```powershell
docker compose --env-file deploy/.env -f deploy/compose.yml -f deploy/compose.milvus.yml up --build -d
```

还需配置真实 Embedding 和模型后再在知识中心建库。Milvus 使用单机嵌入式 etcd 与本地存储，用于验证，不是高可用生产集群。

本次实际构建了前后端源码镜像，并启动独立 Compose 的 PostgreSQL、Redis、Java 与 Nginx，验证数据库迁移、健康探针和浏览器流程。后端构建启用 BuildKit Maven 缓存；首次验证从本机 Maven 仓库预热缓存后使用正式 Dockerfile 构建，没有把缓存命中当作无缓存网络构建耗时。

生产 profile 要求明确数据库、TLS/Secure Cookie、密钥和正式身份来源。空库初始化管理员需要 `BOOTSTRAP_ADMIN_USERNAME` 和不少于 16 字符的 `BOOTSTRAP_ADMIN_PASSWORD`，不会创建演示业务数据。外部系统使用 `COMMERCE_MODE=http`、`COMMERCE_BASE_URL`、`COMMERCE_TOKEN`、`CALLBACK_SECRET`。开启 HTTP 模式会投递已确认并审核的命令，目标系统须先完成独立商户测试，切换 profile 不能替代真实交易验收。契约和试点流程见 `docs/COMMERCE_INTEGRATION.md`。

只读试点检查：`.\scripts\pilot-preflight.ps1 -BaseUrl https://你的试点域名`。只检查健康和配置，失败返回 2，始终不声明生产验收成功。Nginx 只代理公开健康检查；指标端点仍由管理员授权访问。公网 TLS 在外部反向代理配置，Secure Cookie 要求浏览器使用 HTTPS。

## 8. 测试与证据

基本验证：

```powershell
.\scripts\backend.ps1 -Action test
cd frontend
npm.cmd test
npm.cmd run build
```

可选真实依赖测试：设置 `TEST_REDIS_URL`、`TEST_MILVUS_URI`。Milvus 测试使用本地 OpenAI 协议桩提供可重复向量，测试真实建库和混合查询，不测试语义质量。未提供变量时相关测试明确跳过。

PostgreSQL 测试通过 `TEST_DATABASE_URL`、`TEST_DATABASE_USER`、`TEST_DATABASE_PASSWORD` 配置，数据库名称必须包含 `support_verify`；订单项测试可另设 `TEST_ITEM_DATABASE_URL` 指向独立的 `support_verify_items`。测试会重建这些库中的业务夹具，禁止指向日常或正式业务数据库。相同用例重复运行不累计为不同测试。

浏览器验收：先运行全新的隔离沙箱后端，密码使用你设置的专用值，前端通过 Vite 或 Nginx 指向该后端。再执行：

```powershell
cd frontend
$env:E2E_BASE_URL='http://127.0.0.1:15174'
$env:E2E_PASSWORD='专门用于该隔离沙箱的密码'
npm.cmd run test:e2e
```

测试默认使用本机 Edge。流程会创建会话、人工接待、售后单和知识文档，因此不要连接日常数据或真实交易连接器。需要已初始化的未发货 `EC10001`；新增订单项流程还要求 `EC10003` 的订单项为三件且实付 29900 分，保持订单合计不变（独立夹具 SQL：`update order_item set quantity=3 where order_id='EC10003'`）。每次验收采用新建隔离库，避免已完成售后影响下一次验收。

OpenAPI 来源导出：

```powershell
& 'D:\Anaconda\envs\MultiAgent\python.exe' scripts/export-contract.py
```

该脚本仅生成接口工件，不是正常服务依赖。`contracts/openapi.yaml` 使用合法 YAML 1.2 的 JSON 表示，记录 65 个实际路由及核心请求结构；响应并非全部强类型展开，仍需后续完善客户端生成契约。

## 9. 数据备份、恢复与异常处理

- PostgreSQL 使用 `pg_dump -Fc` 导出到受控位置，恢复到全新空库后检查 Flyway 版本、账号和关键业务约束。原文与附件也需要同步备份，只有数据库备份不足以恢复完整知识与凭证。
- 本次在独立验证库完成 dump、restore，恢复库核对六个成功迁移、六个账号和订单项；没有由此宣称全部业务恢复或生产 RPO/RTO 达标。
- 命令 `UNKNOWN` 表示外部结果不明。保留业务号并查询/对账，不换新业务号重发退款。
- 工单、草案、命令与审计在数据库保存；Redis 失效不允许覆盖持久业务事实。
- 当前 checkpoint 记录节点与事实，worker 恢复会重新执行有界运行，尚未实现逐节点精确续跑；重复草案受幂等和运行租约限制，外部模型可能再次计费。
- SSE 输出供应商真实增量，以安全段落转发和持久化；最终答案使用 `answer.snapshot` 替换临时正文，防止重复拼接。缺少正常结束原因的流不标记完成，取消或人工接管后拒绝迟到增量。
- Actuator Prometheus 端点仅管理员可访问；模型/运行与接待指标来源明确，不把 HTTP 请求头计时当答案首字延迟。

## 10. 目录与迁移

`backend/` 为新 Java 后端；`frontend/src/platform/` 为新三端界面；`contracts/` 为接口；`deploy/` 为部署；`scripts/backend.ps1` 为本机入口。旧 Python 服务及原始测试保留，旧聊天页面放在 `/legacy/`，仅用于迁移对照，不属于新 Java API 的完整兼容承诺。

本轮没有改写历史面试数字或把 Java 重构倒填到旧项目日期，也没有自动提交 Git。所有代码与文档保留在工作区供审阅。
