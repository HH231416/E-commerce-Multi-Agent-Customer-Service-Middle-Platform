# Java 自有商城实现与运行

实现日期：2026-12-03。主参考是 [Java 商城设计](JAVA_MALL_REFERENCE_DESIGN.md) 固定提交中的芋道业务设计；本项目自行实现代码，沿用 Java 21、Spring Boot 4.1、Spring JDBC/Flyway、PostgreSQL 与 Vue 3，不引入另一套商城脚手架。

## 已实现的业务范围

| 业务域 | Java 入口（`backend/src/main/java/cn/ecommerce/support/commerce/`） | Vue 入口 |
|---|---|---|
| 商品与规格 | `catalog/CatalogService.java`；现有 product 充当 SPU，新增 product_sku、分类、上下架与版本 | `/mall` 商品筛选、详情和 SKU；`/mall/operations` 商品发布、SKU 价格和上下架 |
| 收货地址 | `customer/AddressService.java`；复用买家账号，支持新增、编辑、逻辑删除 | `/mall/cart` 地址管理 |
| 购物车 | `cart/CartService.java`；持久化、数量调整和失效状态，不锁库存 | `/mall/cart` 商品数量与移除 |
| 结算 | `checkout/CheckoutService.java`；10分钟报价、固定运费、满减/免邮规则、累计比例分摊 | 核算报价、确认地址/优惠/运费/应付；后台计价规则 |
| 订单 | `order/MallOrderService.java`；一单多SKU、幂等、快照、30分钟支付期限、未付款取消 | `/mall/orders` 订单列表、详情和收银台 |
| 库存 | `inventory/InventoryService.java`；预占、释放、出库、换补扣减、人工调整与流水 | `/mall/operations` 现存/占用/可用库存和库存流水 |
| 支付退款 | `payment/PaymentService.java`、`PaymentGateway.java`、`MallWorkers.java` | `/mall/payments` 支付/退款/通知台账、原号查询、异常到账原路退款 |
| 原单履约 | `fulfillment/FulfillmentService.java`；完整订单一次出库、包裹项、事件、买家签收 | 管理员发货，买家查看包裹及确认收货 |
| 客服售后 | 复用现有 `aftersale/`；新增商城订单进入同一套草案、确认、审核、退件、退款及换补 | 订单详情“咨询此订单”，沿用在线客服与售后中心 |

本轮不包含秒杀、供应链采购、分销、跨境税务、任意优惠券叠加、拆单/分批发货和支付机构商户进件。当前运费为店铺固定规则，币种固定 CNY；没有把这些扩展业务描述为已经实现。生产环境仍需根据团队职责细分现有 ADMIN 权限。

## 数据与一致性

- 只新增 `V7__mall_commerce.sql`，未改 V1—V6。已有库在迁移时为商品生成默认 SKU，新库在沙箱数据初始化后补齐；不创建新的演示订单代替下单。
- 订单 `source_system` 区分 LOCAL_MALL、REMOTE、LEGACY。当前 HTTP 交易模式不允许新建本地商城订单；已有本地订单始终按本地来源查询和执行，不被外部 OMS 投影覆盖或发送到 OMS 执行。
- 订单项是新订单事实来源。`shop_order.product_id` 仅兼容旧查询，不能代表多商品订单；商城详情使用完整订单项。
- 地址、商品名称、规格和成交金额保存快照。Agent 的订单查询门面移除地址快照、下单请求键和支付对象，收货地址只在本人或履约管理员的商城详情展示。
- 浏览器只提交 SKU、数量、地址、报价 ID 和请求键，不提交最终实付或退款金额。金额以分存储；优惠、运费使用整数累计比例分摊，余数由后续项吸收，分摊乘法使用 BigInteger 防溢出。
- 下单锁买家幂等范围，依次锁定按 SKU ID 排序的规格和库存，再锁商品；价格/商品/规则版本过期时重新结算。库存不足会回滚整单及全部预占。
- 新商城订单：下单预占、支付保持占用、出库消耗、未付款取消或已付款取消退款成功后释放。库存变动保留业务键流水。新订单的换补复用同一 SKU 库存服务；历史无 SKU 的订单保留旧商品库存兼容分支。
- `paid_minor=0` 直到支付事实确认；应付金额独立保存在 total_minor。payment_status、fulfillment_status、refund_status 分开记录，旧 status 保持兼容。
- 一次原单出库覆盖全部订单项，重复同一运单返回原包裹，其他运单被拒绝；买家本人确认收货记录 BUYER 来源，不宣称承运商已经回调签收。

## 支付渠道与异常处理

三种模式通过独立的 Java 配置设置，不读取旧 Python `.env`。

| 配置 | 行为 |
|---|---|
| `PAYMENT_MODE=sandbox` | 仅 sandbox/test profile 可操作；收银台明确显示无真实扣款，支付与退款均形成持久记录 |
| `PAYMENT_MODE=http` | 调用实现下述协议的商户网关；需要 HTTPS、本地协议测试允许回环 HTTP，商户号及至少32位签名密钥 |
| `PAYMENT_MODE=disabled` | 禁止创建支付单；非沙箱 profile 未指定正式渠道时自动关闭沙箱支付能力 |

正式 HTTP 模式需要 `PAYMENT_BASE_URL`、`PAYMENT_MERCHANT_ID`、`PAYMENT_SECRET`。这是可执行的商户网关适配协议，**不是直接内置支付宝/微信 SDK，也没有完成任何支付机构的真实商户验收**。网关负责其后方支付机构的商户认证、平台签名、凭据和业务状态映射。

渠道请求先将业务号和处理中状态持久化，网络请求在数据库事务外；结果再在订单锁内验证并落库。发送和响应都采用以下签名：

```text
X-Payment-Timestamp: Unix毫秒
X-Payment-Signature: hex(HMAC-SHA256(secret, timestamp + "." + rawJsonBody))
Idempotency-Key: 原支付单ID或原退款单ID
```

签名时间允许前后5分钟。密钥不返回浏览器、不写日志。网关响应与回调必须带原商户、支付单、金额、币种；支付成功及退款成功需要渠道交易号。原支付结果状态为 PENDING / PAID / CLOSED；退款结果为 PENDING / SUCCEEDED / FAILED。查无已受理的支付单时，网关只有在确认该业务号不可能再到账后才可返回 CLOSED，否则返回 PENDING。退款查无原业务号也不能凭空返回 SUCCEEDED。

| 网关路径（均 POST） | 请求字段 | 结果字段 |
|---|---|---|
| `/payments/{paymentId}/submit` | merchantId、paymentId、orderId、amountMinor、currency | merchantId、paymentId、amountMinor、currency、status、providerId；PENDING 可返回 HTTPS checkoutUrl |
| `/payments/{paymentId}/query` | 同上 | 同上 |
| `/payments/{paymentId}/close` | 同上；必须按原业务号确认关闭 | 同上；已支付返回 PAID，无法确认返回 PENDING |
| `/refunds/{refundId}/submit` | 上述原支付信息，加 refundId、refundAmountMinor | merchantId、paymentId、refundId、amountMinor（本次退款额）、currency、status、providerId |
| `/refunds/{refundId}/query` | 同上 | 同上 |

支付通知回调：`POST /api/v1/mall/payments/callback`，同签名，额外带 eventId。回调独立验签，不使用浏览器会话和 CSRF；重放事件必须内容一致。退款通过原退款号主动查询恢复，不要求渠道另发退款回调。

已支付状态不被迟到的待支付或关闭通知覆盖；超时、签名错误、金额不一致保留 UNKNOWN 并按原业务号查询。库存不会在支付结果未知时自动释放。关单后报告到账进入 REVIEW，禁止恢复订单/自动发货；管理员可申请整单原路退款，执行结果确认后标记 LATE_REFUNDED。后台提供原支付单/原退款单查询。

商城资金售后先创建关联原支付的 refund_order，已退与在途额度合计不能超过原支付。支付退款成功后，现有 action_command 才可完成；旧沙箱执行器不会把商城退款直接模拟为成功。换补不创建零金额退款。

## 启动与验收

开发启动沿用 [Java 运行手册](JAVA_PLATFORM.md)。Compose 沿用 `deploy/compose.yml`，新增支付环境变量已写入 `deploy/.env.example`。访问后：

1. 管理员在“商品与库存”发布商品和多个 SKU，必要时创建分类、设置运费/满减。
2. 买家在“青禾商城”选择规格加入购物车，在“购物车与结算”新增地址、核算报价并提交。
3. 在“我的订单”进入收银台；沙箱操作明确无真实扣款。HTTP 模式通过渠道收银台支付，再查询结果。
4. 管理员在“商城订单”查看收货信息、填承运商/运单号并发货；买家确认收货。
5. 点击“咨询此订单”，订单号带入输入框但不自动发送；在原客服页面申请部分退款、退回换货或补发，人工审核并处理。
6. 在“支付与退款”核对原支付、退款及通知，在库存流水核对占用和换补消耗。

新增后端测试：`MallIntegrationTest`（12项，支持独立 PostgreSQL）、`MallPaymentProtocolTest`（5项，本地签名 HTTP 协议桩）、`CommerceContractTest` 中本地与外部订单权威隔离（1项）。既有测试与新测试合计60项；相同用例跨数据库复跑不累加。

```powershell
# 默认隔离H2
.\scripts\backend.ps1 -Action test

# 新商城测试切换到已创建的独立PostgreSQL数据库
$env:TEST_MALL_DATABASE_URL='jdbc:postgresql://127.0.0.1:15435/support_verify_mall'
$env:TEST_DATABASE_USER='support'
# TEST_DATABASE_PASSWORD 在本机设置，不写进共享文档
.\scripts\backend.ps1 -Action test

cd frontend
npm.cmd test
npm.cmd run build
# 仅对独立业务沙箱，E2E_PASSWORD设为该沙箱账号密码
$env:E2E_BASE_URL='http://127.0.0.1:15175'
npm.cmd run test:e2e -- mall.spec.ts
```

浏览器测试通过界面新建商品、地址和订单，完成沙箱支付、原单发货/签收、订单咨询、部分退款、退回换货和补发。测试会留下专用验收商品、订单及审计记录，不用于生产。最新结果见 [商城验证记录](validation/java-mall-2026-12-03.json)。

本轮未调用付费模型、未宣称真实渠道到账、未把本地包裹事件等同真实物流回调，也未将容器运行等同指定生产环境验收。
