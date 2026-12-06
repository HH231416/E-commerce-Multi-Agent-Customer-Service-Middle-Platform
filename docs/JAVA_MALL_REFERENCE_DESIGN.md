# Java 商城主参考选型与本项目落地设计

核查日期：2026-12-03。本次任务是从 GitHub 选择完整 Java 商城并确立商城设计；未将参考项目安装为当前系统、未部署其服务，也未把设计文档计作功能实现。

**实现状态更新（2026-12-03）：** 用户随后授权实现，已在本项目新增 Java 交易域与 Vue 商城页面。下文“新增/尚未实现”描述保留为选型时的设计基线，当前代码与验证状态以 [商城实现手册](JAVA_MALL_IMPLEMENTATION.md) 和 [能力台账](JAVA_CAPABILITY_LEDGER.md) 为准。没有直接引入参考项目源码或脚手架。

## 1. 选型结论

确定采用 **芋道商城：`YunaiV/ruoyi-vue-pro` 中的商城、会员和支付业务设计**作为本项目商城模块的主参考，管理页面参考其配套 `yudaocode/yudao-ui-admin-vue3`。AgentServe 继续作为客服运营和业务交互的补充参考。

参考项目采用多模块 Spring Boot 架构，商品、交易、营销、支付等业务分域清晰，符合当前项目从模块化单体起步的方向。当前仓库继续使用 Java 21、Spring Boot 4.1、Spring AI 2、Vue 3、TypeScript、PostgreSQL、Spring JDBC/Flyway、Redis、Milvus；本次决定复用业务设计，而不是整体引入芋道脚手架或更换 ORM、数据库和认证系统。

以 `master-jdk17` 分支作为主要源码核对对象。其根 POM 实际声明 Java 17、Spring Boot 3.5.16；本项目使用 Java 21 不意味着可以直接把该分支依赖混入 Boot 4.1。主分支 README 同时介绍多个 JDK 分支，引用时必须注明具体分支。

## 2. 候选对比与依据

| 候选 | 本次核查到的内容 | 与当前目标的关系 | 结论 |
|---|---|---|---|
| [芋道 ruoyi-vue-pro](https://github.com/YunaiV/ruoyi-vue-pro) | README、固定提交下商城/支付目录、关键业务源码、根 POM、MIT 许可证；配套 Vue 3 目录树 | 商城交易、支付退款、通知补偿、商品 SKU、运营页面覆盖较广；保留现有客服中台也能按域吸收 | **主参考** |
| [macrozheng/mall](https://github.com/macrozheng/mall) | README、完整目录树、订单/库存服务路径，Apache-2.0 许可证元信息；本轮未深入其业务实现 | 前台商城、后台管理和订单流程结构清楚；可作辅助对照 | 备选 |
| [newbee-ltd/newbee-mall](https://github.com/newbee-ltd/newbee-mall) | README、目录树和 GPL-3.0 许可证元信息；主仓库 README 指出 Thymeleaf，Vue 3/API 在其他系列仓库 | 起步较轻，主仓库并非当前需要的 Vue 3 全栈组合；不把系列仓库的功能自动算入主仓库 | 本轮不作主参考 |

以上是适配当前需求的判断，不是全网排名、性能排名或生产可靠性认证。仓库活跃、文件存在、README 宣称均不能代替实际运行验收。

## 3. 固定来源与可复核代码

后端固定提交：[`2601c832abc997d86879f6901dcaaadd0aa65810`](https://github.com/YunaiV/ruoyi-vue-pro/tree/2601c832abc997d86879f6901dcaaadd0aa65810)，分支 `master-jdk17`。

前端固定提交：[`09932226b1a2350dabbbad4b2e9ea52855a1d86d`](https://github.com/yudaocode/yudao-ui-admin-vue3/tree/09932226b1a2350dabbbad4b2e9ea52855a1d86d)，分支 `master`。

| 核对点 | 固定源码入口 | 可以确认的内容 |
|---|---|---|
| 订单全链路 | [TradeOrderUpdateServiceImpl](https://github.com/YunaiV/ruoyi-vue-pro/blob/2601c832abc997d86879f6901dcaaadd0aa65810/yudao-module-mall/yudao-module-trade/src/main/java/cn/iocoder/yudao/module/trade/service/order/TradeOrderUpdateServiceImpl.java) | 服务端算价、订单项快照、支付单关联、支付金额和业务号校验、取消、发货、收货 |
| 订单项售后 | [AfterSaleServiceImpl](https://github.com/YunaiV/ruoyi-vue-pro/blob/2601c832abc997d86879f6901dcaaadd0aa65810/yudao-module-mall/yudao-module-trade/src/main/java/cn/iocoder/yudao/module/trade/service/aftersale/AfterSaleServiceImpl.java) | 订单项归属、售后状态、审核、退件、退款及撤销处理 |
| SKU 库存 | [ProductSkuServiceImpl](https://github.com/YunaiV/ruoyi-vue-pro/blob/2601c832abc997d86879f6901dcaaadd0aa65810/yudao-module-mall/yudao-module-product/src/main/java/cn/iocoder/yudao/module/product/service/sku/ProductSkuServiceImpl.java) | SKU 库存增减、扣减影响行数校验、SPU 库存同步 |
| 支付单 | [PayOrderServiceImpl](https://github.com/YunaiV/ruoyi-vue-pro/blob/2601c832abc997d86879f6901dcaaadd0aa65810/yudao-module-pay/src/main/java/cn/iocoder/yudao/module/pay/service/order/PayOrderServiceImpl.java) | 支付创建、提交、渠道结果处理与同步查询 |
| 退款单 | [PayRefundServiceImpl](https://github.com/YunaiV/ruoyi-vue-pro/blob/2601c832abc997d86879f6901dcaaadd0aa65810/yudao-module-pay/src/main/java/cn/iocoder/yudao/module/pay/service/refund/PayRefundServiceImpl.java) | 退款记录、结果未知查询、渠道通知与状态保护 |
| 可靠通知 | [PayNotifyServiceImpl](https://github.com/YunaiV/ruoyi-vue-pro/blob/2601c832abc997d86879f6901dcaaadd0aa65810/yudao-module-pay/src/main/java/cn/iocoder/yudao/module/pay/service/notify/PayNotifyServiceImpl.java) | 先持久化通知任务，事务提交后执行通知，保留通知次数与下次执行时间 |
| 订单状态 | [TradeOrderStatusEnum](https://github.com/YunaiV/ruoyi-vue-pro/blob/2601c832abc997d86879f6901dcaaadd0aa65810/yudao-module-mall/yudao-module-trade-api/src/main/java/cn/iocoder/yudao/module/trade/enums/order/TradeOrderStatusEnum.java) | 明确区分待支付、待发货、已发货、完成、取消 |
| Vue 管理页面 | [商城页面目录](https://github.com/yudaocode/yudao-ui-admin-vue3/tree/09932226b1a2350dabbbad4b2e9ea52855a1d86d/src/views/mall)、[支付页面目录](https://github.com/yudaocode/yudao-ui-admin-vue3/tree/09932226b1a2350dabbbad4b2e9ea52855a1d86d/src/views/pay) | 目录树确认存在商品、订单、售后、配送、支付单、退款单、通知管理页面；本轮未运行或逐页审查 |

读取到的后端源码只用于审查，放在被忽略的 `.runtime/mall-research/`，未复制到业务源码。远程 raw 域名连接失败后通过 GitHub API 完成关键核查；整个仓库递归树读取中断后，改查固定提交下的商城、支付子目录，避免把网络失败判断为模块缺失。

## 4. 必须修正或自行实现的地方

1. **模块存在不等于默认可启动商城。** 该固定提交根 POM 的商城、支付、会员模块处于注释状态；直接启动基础脚手架不能自动得到完整商城。
2. **售后期限不能照抄。** 已读取的售后资格方法仍有“超过一定时间不允许售后”的待办。本项目保留已有期限核验，增加商品分类、政策版本和人工例外审批。
3. **金额不能交给 Agent 或浏览器决定。** 参考实现允许请求带退款金额并校验上限。本项目保留服务端按订单项实付和可用数量计算金额、买家确认版本的规则，不接受模型提供最终金额。
4. **订单项退款不自动等于换货补发。** 本项目已实现独立换补履约；本轮未确认参考项目完整换货补发闭环，继续保留本项目独立实现。
5. **多租户不能直接等同多店铺。** 保留现有 tenant、shop、shop_membership 和每次资源校验；向交易域新增的表、接口、任务都必须携带同一范围。
6. **订单状态存在同名异义。** 芋道 `DELIVERED` 是“已发货”，本项目 `DELIVERED` 是“已签收”。只参考业务阶段，不能直接导入枚举。对接芋道时，20 映射 SHIPPED，30 在核验签收/完成事实后映射本地已签收视图。
7. **MIT 以 LICENSE 正文为准。** 固定提交许可证明确要求复制软件或实质部分时附版权和许可声明；不沿用 README 中“不用保留 Copyright”的宽泛说法。页面素材、商标、第三方依赖需分别核对。

## 5. 更新后的系统范围

当前项目扩展为“**自有商城交易模块＋电商多智能体客服中台**”。商城模块产生真实持久化业务订单，客服中台查询该业务事实并发起受控售后。模块内的支付渠道可选择本地沙箱或正式渠道，不能把本地模拟支付成功写成银行/支付机构已结算。

同一套 Java 部署按业务域组织，数据库统一 PostgreSQL。服务调用默认使用类型化接口；现有 HTTP 连接器保留用于外部 OMS/商城。不要让同一笔订单同时被本地商城和外部连接器当作权威来源。

```mermaid
flowchart LR
  Buyer[Vue 买家商城] --> Commerce[Java 商城交易域]
  Staff[Vue 运营后台] --> Commerce
  Buyer --> Support[Vue 客服入口与 Java 客服域]
  Support --> Tools[受控业务工具]
  Tools --> Commerce
  Tools --> External[外部 OMS 连接器]
  Commerce --> Payment[支付与退款渠道适配]
  Commerce --> Store[(PostgreSQL 与事务事件)]
  Commerce --> Fulfillment[库存与物流履约]
```

需要为订单保存 `source_system`、`external_order_id`（如有）和数据版本，唯一约束包含来源与店铺；本地订单由商城服务更新，外部订单由连接器维护投影。Agent 只能按来源路由到对应服务，不能直接写交易表。

## 6. 模块与当前代码衔接

以下是确定的目标设计，标“新增”的部分尚未实现。

| 模块/包 | 目标职责 | 当前基础与改造 |
|---|---|---|
| `commerce.catalog` | 分类、SPU、SKU、规格、价格、上下架、商品展示 | 新增；从现有 product 演进，订单项关联 SKU，保留已售商品快照 |
| `commerce.customer` | 买家收货地址与授权 | 新增；复用 account 身份，不建立第二套登录 |
| `commerce.cart` | 买家购物车、SKU 数量、失效商品提示 | 新增；购物车不是锁库存，价格以结算重新计算为准 |
| `commerce.checkout` | 报价、优惠与运费分摊、有效期、版本 | 新增；复用服务端金额和版本思想，形成结算快照 |
| `commerce.order` | 下单、订单项快照、取消、支付联动与超时关单 | 扩展 shop_order/order_item；现有 CommerceService 成为查询门面 |
| `commerce.inventory` | SKU 可用/占用库存、预占单、释放/消耗、流水 | 新增；现有补发库存扣减改调用统一库存服务，避免两套扣减规则 |
| `commerce.payment` | 支付单、退款单、渠道请求与通知、查询补偿 | 新增；订单已付款只能来自可信渠道事实或明确沙箱操作 |
| `commerce.fulfillment` | 原订单发货、包裹、轨迹、签收、退件核验 | 新增原订单履约；复用并统一现有 replacement_delivery 的审计与身份边界 |
| `aftersale` | 申请、本人确认、审核、订单项数量和金额配额 | 保留现有模块；与商城售后执行接口衔接，避免新建第二套售后单 |
| `integration` | 本地/外部业务路由与投影 | 保留 CommerceConnector、CommandDispatcher、OrderProjection；本地模式改读写真实商城业务 |

建议后续按目录实现，不先拆新仓库、微服务注册中心或第二套商城运行环境。高并发秒杀、分销、直播、复杂页面装修、钱包充值和供应链采购不作为本轮商城闭环的必需依赖。

## 7. 数据模型与兼容迁移

| 目标数据 | 关键约束 |
|---|---|
| `product_spu`、`product_sku`、商品分类/规格 | 租户店铺范围、SKU 编码唯一、上下架、整数金额；SPU 展示库存由 SKU 汇总 |
| `customer_address`、`cart_item` | 地址和购物车归买家；一个买家/店铺/SKU 一条有效购物车项 |
| `checkout_quote` | 买家、SKU/数量、商品版本、金额明细、过期时间、规则版本与摘要 |
| 扩展 `shop_order`、`order_item` | 一单多 SKU；总额与订单项分摊守恒；订单号幂等；地址/商品/价格快照不可随原数据修改 |
| `inventory_stock`、`inventory_reservation`、`inventory_ledger` | 可用数非负；订单/SKU/动作键唯一；预占释放或消耗一次；每次库存变动有流水 |
| `payment_order`、`payment_attempt`、`payment_notification` | 交易号、渠道号、金额/币种校验；验签、重复事件和终态保护；渠道超时保持未知 |
| `refund_order` | 关联原支付与现有售后命令；累计已退＋在途预留不超过原实付；按原业务号查单 |
| `shipment`、`shipment_item`、`shipment_event` | 发货需已付款、库存可履约；包裹与订单项数量守恒；原订单和换补来源明确 |

只追加 Flyway 迁移，不改已应用的 V1—V6。现有 product/order_item 字段按兼容迁移增加 SPU/SKU 关系，历史商品生成默认 SKU；双读过渡后再移除冗余。现有 shop_order.product_id 为历史兼容字段，新订单以 order_item 为准，多商品订单不能继续假设一个 product_id 代表全单。

当前订单单一 status 同时包含履约和全额退款语义，需要渐进增加 `payment_status`、`fulfillment_status`、`refund_status`；旧 status 作为兼容视图保留到买家、坐席、Agent 和外部接口完成迁移。

## 8. 必须打通的交易流程

1. 买家浏览商品，选择 SKU 和数量，加入购物车或立即购买；服务端过滤下架、越权和无库存商品。
2. 服务端生成结算报价和地址快照，分摊优惠与运费；客户端只提交选择和报价标识。
3. 下单事务锁定所需库存，持久化订单/订单项/预占单和事件；固定 SKU 排序加锁防止多商品死锁，同一请求键重复返回原订单。
4. 支付单先持久化，通过事务事件触发渠道请求，渠道网络调用放在数据库事务外；支付成功必须校验渠道、商户业务号、金额、币种和签名。
5. 超时关单先查支付事实。支付结果未知时不释放库存或重发支付；关单与迟到支付并发时记录异常并按原交易对账，已收款且无法履约须进入受控退款。
6. 已付款订单由授权员工出库，原库存预占转消耗，写包裹与订单项关联；重复出库不重复扣库存。
7. 买家或可信物流事实确认签收，客服才能按适用规则准备售后；自动确认收货是业务完成策略，不能伪造承运商签收证据。
8. 订单项退款沿用现有草案、本人确认、审核、退件、命令、回调和对账；退款到账与售后申请状态分别展示。
9. 换货/补发申请审核后另建履约，不复用原支付单制造零金额退款；退回商品是否回补可售库存必须经过质检决定。

库存方案是本项目明确选择：下单预占、支付保持预占、发货消耗、取消释放。参考代码中出现库存增减，不代表已经验证了与此完全相同的库存预占模型。

## 9. Vue 页面与权限

买家增加商品列表/详情、SKU 选择、购物车、结算、地址、收银台、订单列表/详情、物流页面。复用现有登录和客服入口，订单详情可带明确订单号跳转咨询，不向 Agent 暴露完整收货地址或支付凭据。

运营端增加商品/SPU/SKU、库存与流水、订单与发货、支付与退款、通知异常/对账页面。已有售后中心继续承担审核与换补处理，不新建重复的售后审核入口。客服坐席默认只读订单，仓库、支付运营、售后审核通过具体权限点控制；ADMIN 仅为当前简单角色模型的过渡。

前端菜单和可见按钮不承担最终权限判断；每个后端动作均验证 tenant、shop、买家归属、业务状态及具体权限。支付密钥只在服务端配置，用户点击“我已支付”只能触发查单，不能写 PAID。

## 10. 实施顺序与验收标准

| 顺序 | 可独立验收的交付 | 必需验证 |
|---|---|---|
| 1 | 商品/SKU、分类、上下架与买家浏览 | 跨店铺隔离、下架不可下单、历史订单不随改价变化 |
| 2 | 地址、购物车、报价、订单与库存预占 | 服务端计价、分摊守恒、重复提交、最后一件竞争、多 SKU 事务回滚、取消只释放一次 |
| 3 | 支付单、沙箱渠道与正式渠道适配 | 验签、错误金额、重复/乱序回调、超时查询、关单与迟到支付；本地沙箱不能冒充渠道到账 |
| 4 | 原订单出库、物流与签收 | 重复发货不重复扣库存、数量守恒、越权发货、运输与签收区分 |
| 5 | 与现有售后/Agent 联动 | 新下单订单可查询和售后；部分退款余数、换补履约、人工接管和资金红线回归 |
| 6 | Vue 全流程和容器回归 | 新买家浏览→下单→支付→发货→签收→咨询→部分退款或换补，不靠种子订单完成主链路 |

本次只完成来源核查、主参考选择和设计确定；上表新增模块未开始编码。当前已有 42 项后端测试等历史结果保持原边界，不作为新增商城的验收。真实支付、真实物流与生产试点仍要求对应渠道资源。模型评测继续遵守“先实现工具，暂不付费调用”的用户要求。
