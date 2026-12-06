# 交易系统连接与试点实施

当前 Java 项目支持本地业务库和远程 HTTP 交易系统两种模式。远程适配器已经实现，不等于淘宝、拼多多、Shopify 或支付渠道已联调。

2026-12-03 新增设计决策：以 [芋道商城为主参考](JAVA_MALL_REFERENCE_DESIGN.md)，在当前项目内补齐自有商城，不再把“另找外部商城”作为本地业务闭环的前提。下表是外部系统接入选项，已有 HTTP 连接器继续保留。随后已按授权完成商城交易域与 Vue 页面，见 [商城实现与支付网关契约](JAVA_MALL_IMPLEMENTATION.md)；本地订单不会被外部OMS覆盖或执行。

## 可以接哪些系统

| 目标 | 适用条件 | 本项目如何衔接 |
|---|---|---|
| 自有 Java 商城、OMS、ERP | 能控制服务端 API 和测试商户，适合作为第一个完整闭环 | 目标系统提供下述契约，或增加协议转换服务；订单、库存和资金事实归交易系统 |
| AgentServe 的业务模块 | 适合本地对照和功能验证 | 需单独实现契约转换和身份绑定；其默认 mock 不能成为真实渠道到账证据 |
| Shopify | 有可用店铺、应用授权及相应资源权限，适合独立站 | 在交易域适配官方 Admin API、Webhook 和退款资源，保留该平台的金额、库存、权限与限流语义 |
| 淘宝／天猫、京东、拼多多、抖店 | 有商家授权、应用资质与对应开放平台权限 | 按所获权限实现平台适配，验证订单拉取、售后受理和回调；不能假设个人账号即可操作所有退款 |
| 快递100、快递鸟或承运商接口 | 有服务授权、单号查询和隐私字段权限 | 在交易域整合轨迹服务，客服只读取授权订单的物流结果；轨迹查询不等于仓库发货 |

建议先用自有商城／OMS 测试环境，完成真实订单读写、幂等、超时查询和回调，再根据已有商户资源选一个平台。当前没有商户接口和部署目标，因此没有执行任何外部资金操作或生产部署。

## 配置与身份

在独立 Java 部署配置中设置 `COMMERCE_MODE=http`、`COMMERCE_BASE_URL`、`COMMERCE_TOKEN`、`CALLBACK_SECRET`。密钥从环境或密钥管理系统注入，不提交仓库。公网连接使用 HTTPS。默认 `local` 保持可运行的业务沙箱。

请求固定携带 `Authorization: Bearer …`、`X-Tenant-Id`、`X-Shop-Id`、`X-Actor-Id`。这些字段来自当前服务端会话或已持久化命令，不能接受模型传入身份。交易域必须验证服务凭证、租户店铺、客户资源归属以及买家与外部平台账号的绑定。

## HTTP 契约

基地址由配置决定，路径不能由模型任意指定。金额为整数最小货币单位，时间为 Unix 毫秒，版本为正整数。

| 方法与路径 | 请求 | 响应要求 |
|---|---|---|
| `GET /products` | 授权上下文 | `{items:[...]}`，每项含 id、tenantId、shopId、name、description、priceMinor |
| `GET /orders` | 授权上下文 | `{items:[...]}`，订单含 tenantId、shopId、customerId；买家只返回本人订单 |
| `GET /orders/{id}` | 明确订单号 | id、tenantId、shopId、customerId、productId、productName、status、paidMinor、refundedMinor、currency、version、signedAt、tracking、items |
| `GET /orders/{id}/logistics` | 同一订单归属 | orderId、tenantId、shopId、customerId、status、summary，以及可选轨迹明细 |
| `POST /orders/{id}/aftersale-quotes` | `{operation,items:[{itemId,quantity}]}` | eligible、quoteId、orderVersion、amountMinor、currency、expiresAt；整单 items 为空数组 |
| `GET /aftersale-quotes/{quoteId}` | 原报价标识和买家上下文 | 同上；买家确认前再次核验，执行时交易域还需核验余额与报价 |
| `POST /aftersale-commands` | externalId、orderId、operation、amountMinor、currency、items、quoteId | externalId、status、amountMinor、currency；幂等键等于 externalId |
| `GET /aftersale-commands/{externalId}` | 原业务号 | 同一结构，未知不能伪造 FAILED 或 SUCCEEDED |
| `POST /aftersale-commands/{externalId}/delivery` | `{carrier,trackingNo}`，幂等键为 `delivery-{externalId}` | status=SHIPPED、carrier、trackingNo；交易域原子处理库存与出库，重复请求返回原发货结果 |
| `POST /aftersale-commands/{externalId}/received` | `{}`，幂等键为 `receipt-{externalId}` | status=DELIVERED；验证买家身份并持久化签收 |

订单项必须含 id、productId、quantity、paidMinor、refundedMinor、servicedQuantity。订单项实付、已退款合计分别等于订单合计。已有本地消费量不能被落后的远程快照清零。商品和订单项标识必须在该适配域内全局唯一；适配原平台时建议带租户／店铺命名空间。

动作支持 `CANCEL`、`RETURN_REFUND`、`PARTIAL_REFUND`、`EXCHANGE`、`REPLACEMENT`。换货和补发 amountMinor=0，命令成功只表示交易域已受理，随后仍需出库与买家签收。每个订单同时处理一笔售后；已完成订单项售后的订单继续按订单项申请，整单残余退款需人工核验，避免对已换补数量重复退款。

本地默认规则为签收七天内、无额外运费退款、按订单项实付分摊；金额由服务端生成。若目标系统优惠、税费、运费或汇率口径不同，应先统一分摊规则，报价不一致时阻止申请，不能以本地金额覆盖远程金额。

## 超时、回调与人工对账

提交命令前持久化业务号与 Outbox，网络请求在数据库事务外。连接失败、响应丢失、实例在提交后退出时，状态保持 UNKNOWN；后续只 GET 原业务号，禁止换号重发。查询使用租约、指数退避，最多自动尝试 20 次，再将 Outbox 标为 DEAD，资金和数量配额继续保留。管理员在售后详情按原业务号人工查询；只有可信终态释放或消耗配额。

交易域若返回明确未受理，也应在业务号查询接口提供可核验的 FAILED 事实。不能单凭网络 4xx、超时或查不到记录就推断资金未执行。

异步结果回调 `POST /api/v1/integrations/callback`：原始 JSON 含 eventId、commandId、status、amountMinor、externalId、occurredAt。`X-Callback-Signature` 为原始请求体的 HMAC-SHA256 十六进制，密钥 `CALLBACK_SECRET`；时间窗口五分钟。重复事件同内容幂等，不同内容拒绝；终态不能被后续冲突回调改写。更长期漏单走业务号查询对账。

## 试点执行与验收

1. 准备独立测试商户、回调域名、TLS、密钥、买家绑定和可回滚版本；先关闭模型写入，确认交易规则及权限。
2. 验证订单归属、商品与订单项合计、报价过期／版本变化、同幂等键不同载荷、余额与库存竞争。
3. 验证请求已到达但响应丢失、应用重启、重复／乱序回调、20 次后人工查询、换补重复发货和签收。
4. 用沙箱订单完成买家申请、商家审核、仓库退件核验、渠道执行、回调、账单对账。退款以渠道账单为准。
5. 小范围灰度，监控 UNKNOWN、DEAD、超时、失败率、人工接待积压和模型费用；模型不可用应保留只读查询与人工接待。
6. 回滚先停新动作与自动投递，保留原数据库和业务号，继续核对已在途命令；不要通过恢复旧库重放资金请求。

本地 `CommerceContractTest` 只验证 HTTP、身份范围、报价回滚和丢失响应后的查询，不是外部平台验收记录。
