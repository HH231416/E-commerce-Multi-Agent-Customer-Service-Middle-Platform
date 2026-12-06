# AgentServe 补充参考核对

日期：2026-12-03。仅只读检查 `D:/xm/agent-serve-master/agent-serve-master`，没有启动、修改该参考项目，没有访问其公开演示环境。

## 结论

可以借鉴产品与业务设计，尤其是完整运营导航、库存流水、退款处理和模型提供方拆分。不直接将其称为已接入拼多多的生产交易系统，也不整体替换本项目的 Java 后端。

## 已核对的事实

- README 明确将拼多多标为演示场景；架构为 Vue 3、FastAPI、MySQL、OpenSearch，以及可选 Redis/Celery。
- `backend/app/providers/business.py` 提供 mock/http 两条路径，mock 路径进入 `run_mock_tool`；HTTP 路径提供订单、物流、商品、库存、退款资格、取消与申请退款等接口适配。存在 HTTP 代码不等于第三方平台已联调。
- `backend/app/services/eshop.py` 提供商品库存、下单占用、发货、取消、退款审核/收件/完成和库存流水等业务逻辑；支付退款记录仍不能证明真实渠道到账。
- `backend/app/providers/ai.py` 分别封装对话、Embedding、Rerank，并检查流式回答是否完整结束，值得参考。
- 前端具有独立商品、库存、订单、物流、支付、退款、客户与知识运营页面；这是本项目补齐全栈业务界面的有用参照。
- 本地根 LICENSE 为 Apache License 2.0。当前只参考设计；若直接复制代码、图片或其他工件，需要保留相应许可证、版权与变更说明。

## 吸收方式

1. Java 售后增加订单项、可售后数量、服务端实付分摊、部分退款余数和独立换货补发物流。
2. 工具适配延续显式交易 HTTP 契约，读写分权，身份来自服务端，超时后按原业务号查询。
3. Rerank 与 Chat/Embedding 分别配置；记录失败与降级，不把融合分数当精排模型分数。
4. 供应商真实流式增量进入持久事件，前端显示生成正文，并以最终状态校验完整性。
5. 保留 Vue＋Java＋PostgreSQL＋Milvus 主方向，不引入 Python、MySQL、OpenSearch 第二套业务运行栈。

## 证据边界

本次没有发现可用来确认该项目真实拼多多、真实支付、生产容量验收的运行证据；未复现其服务或测试。源码与文档只能支持对应的静态实现判断。
