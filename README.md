# 电商多智能体客服中台

Vue 3 + TypeScript + Java 21 + Spring Boot 4.1 + Spring AI 2.0 的全栈客服应用，提供买家服务入口、人工客服工作台和运营管理端。

核心流程：**咨询与业务查询 → 人工接待 → 售后草案 → 买家确认 → 商家审核 → 执行命令 → 回调与对账**。

已扩展自有 Java 商城：**商品/SKU → 购物车与地址 → 服务端报价 → 下单预占 → 支付 → 原单发货签收 → 客服售后**。运行方式、商户支付网关契约和验证边界见 [商城实现手册](docs/JAVA_MALL_IMPLEMENTATION.md)。

当前默认采用业务沙箱运行，不产生真实资金动作。对话模型和 Milvus 可以通过独立配置启用；本地确定性回归、真实组件集成、真实模型质量及外部交易验收分别记录。

## 快速启动

需要 Java 21、Maven 3.8.8+、Node.js 22+。本次工作区已准备独立 Java 21 工具链，启动脚本会自动优先使用。

在项目根目录启动后端：

```powershell
.\scripts\backend.ps1 -Action run
```

默认 API 为 `http://127.0.0.1:8080`，本地数据保存在 `backend/data/`。首次初始化的沙箱账号为 `buyer`、`buyer2`、`support`、`support2`、`admin`、`outsider`；未配置密码时，随机密码只写入 `backend/data/sandbox-access.txt`，不写入日志或源码。

另开终端启动前端：

```powershell
cd frontend
npm.cmd ci
npm.cmd run dev
```

访问 `http://localhost:5173`。买家进入在线客服，员工进入服务总览。默认无需启动旧 Python 服务、Redis 或 Milvus。

## 主要能力

- Vue 买家商城、商品详情和SKU、地址购物车、满减/运费报价、订单与收银台；管理员商品库存、原单履约、支付退款台账。
- Java 多SKU订单快照、库存预占与流水、支付沙箱/签名HTTP商户网关、通知去重、超时查询、异常到账退款与既有售后联动。
- 多租户、店铺成员关系、店铺切换，服务端资源授权与 CSRF 防护。
- 独立会话、消息去重、持久运行状态、SSE 游标恢复和附件授权下载。
- 商品与售后有界 Agent、只读查询快捷路径、工具许可、调用预算、使用量记录。
- 人工队列、并发抢单、接待容量、交接信息、人工回复、转派与 AI 输出隔离。
- 售后资格和金额预检、持久草案、版本确认、人工审核、退件核验、幂等命令及对账。
- 订单项数量与金额预留、部分退款余数分摊、换货／补发出库与买家签收，Vue 页面完整操作。
- HTTP 订单／商品／物流／售后报价与执行适配，结果不明查询、租约、退避与人工对账。
- 知识上传、审核、可见范围、发布切换、立即撤回、引用和检索验证。
- 运行追溯、反馈复核、规则契约报告、服务总览和 Prometheus 指标。
- PostgreSQL/Flyway；可选 Redis 配额与共享会话；可选 Milvus Dense + 原生 BM25 + RRF。
- 标准与 DashScope 精排协议、真实供应商流增量转发和终态校验；独立固定集评测工具默认离线、不调用付费模型。

## 验证

```powershell
.\scripts\backend.ps1 -Action test
cd frontend
npm.cmd test
npm.cmd run build
```

真实 Redis/Milvus 测试通过环境变量显式启用。浏览器验收使用独立测试应用和 Edge，命令及环境见运行手册。

## 文档

- [Java 全栈运行与验收手册](docs/JAVA_PLATFORM.md)
- [实现与验证能力台账](docs/JAVA_CAPABILITY_LEDGER.md)
- [交易连接器契约与试点验收](docs/COMMERCE_INTEGRATION.md)
- [固定集模型评测工具](docs/MODEL_EVALUATION.md)
- [AgentServe 参考审查与吸收方式](docs/AGENTSERVE_REFERENCE_REVIEW.md)
- [Java 商城主参考：芋道选型与落地设计](docs/JAVA_MALL_REFERENCE_DESIGN.md)
- [Vue＋Java 全栈优化方案](docs/电商多智能体客服中台_VueJava全栈落地优化方案.md)
- [OpenAPI 契约](contracts/openapi.yaml)
- [部署配置](deploy/compose.yml)
- [旧 Python 原型说明](docs/PYTHON_PROTOTYPE.md)

旧 `agents/`、`service/`、`Mcpserver/`、`tests/`、`RAG_data/` 和原始评测文件仍保留用于迁移对照。旧架构文档、历史数字和报告不自动代表 Java 版本结果。
