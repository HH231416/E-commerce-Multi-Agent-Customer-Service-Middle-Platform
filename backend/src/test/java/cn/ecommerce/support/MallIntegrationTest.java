package cn.ecommerce.support;

import static org.junit.jupiter.api.Assertions.*;

import cn.ecommerce.support.aftersale.*;
import cn.ecommerce.support.commerce.cart.*;
import cn.ecommerce.support.commerce.catalog.*;
import cn.ecommerce.support.commerce.checkout.*;
import cn.ecommerce.support.commerce.customer.*;
import cn.ecommerce.support.commerce.fulfillment.*;
import cn.ecommerce.support.commerce.inventory.*;
import cn.ecommerce.support.commerce.order.*;
import cn.ecommerce.support.commerce.payment.*;
import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.integration.CommerceService;
import cn.ecommerce.support.shared.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(
    properties = {
      "platform.workers-enabled=false",
      "platform.sandbox-password=Mall-Test-Only-2026!",
      "platform.model.enabled=false",
      "platform.knowledge.mode=local",
      "platform.payment.mode=sandbox"
    })
@ActiveProfiles("test")
class MallIntegrationTest {
  @Autowired Db db;
  @Autowired IdentityService identities;
  @Autowired CatalogService catalog;
  @Autowired AddressService addresses;
  @Autowired CartService cart;
  @Autowired CheckoutService checkout;
  @Autowired MallOrderService orders;
  @Autowired InventoryService inventory;
  @Autowired PaymentService payments;
  @Autowired FulfillmentService fulfillment;
  @Autowired ItemAftersaleService items;
  @Autowired AftersaleService aftersales;
  @Autowired CommandService commands;
  @Autowired ReplacementService replacements;
  @Autowired CommerceService commerce;
  Actor buyer, buyer2, admin, support;
  String address;

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry r) {
    String url =
        System.getenv()
            .getOrDefault(
                "TEST_MALL_DATABASE_URL",
                "jdbc:h2:mem:mall-tests;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
    if (!url.startsWith("jdbc:h2:") && !url.contains("support_verify_mall"))
      throw new IllegalArgumentException("商城测试必须使用独立support_verify_mall数据库");
    r.add("spring.datasource.url", () -> url);
    r.add(
        "spring.datasource.username",
        () -> System.getenv().getOrDefault("TEST_DATABASE_USER", "sa"));
    r.add(
        "spring.datasource.password",
        () -> System.getenv().getOrDefault("TEST_DATABASE_PASSWORD", ""));
  }

  @BeforeEach
  void setup() {
    buyer = identities.byId("buyer");
    buyer2 = identities.byId("buyer2");
    admin = identities.byId("admin");
    support = identities.byId("support");
    db.update("delete from commerce_policy where shop_id='shop-demo'");
    address =
        Db.text(
            addresses.save(
                buyer,
                null,
                new AddressService.Input("测试收件人", "13800138000", "浙江省杭州市西湖区", "测试街道1号")),
            "id");
  }

  String sku(int stock, long price) {
    var p =
        catalog.create(
            admin,
            new CatalogService.ProductInput(
                "商城验证商品 " + Json.id(),
                "自建商品闭环，不使用种子订单",
                null,
                List.of(new CatalogService.SkuInput(Json.id(), "白色 / 标准款", price, stock))));
    return Db.text(db.one("select * from product_sku where product_id=?", p.get("id")), "id");
  }

  Map<String, Object> quote(String sku, int q) {
    return checkout.quote(
        buyer, new CheckoutService.Input(address, List.of(new CheckoutService.Line(sku, q))));
  }

  Map<String, Object> order(String sku, int q) {
    return orders.create(buyer, Db.text(quote(sku, q), "id"), Json.id());
  }

  void pay(String id) {
    payments.create(buyer, id);
    payments.operate(buyer, id, "submit");
  }

  void deliver(String id) {
    pay(id);
    fulfillment.ship(admin, id, "测试承运商", "TEST-" + id, Json.id());
    fulfillment.received(buyer, id);
  }

  String approve(String order, String operation, String item, int q) {
    var draft =
        items.prepare(
            buyer,
            null,
            order,
            operation,
            List.of(new ItemAftersaleService.Selection(item, q)),
            "集成验证售后",
            Json.id());
    var c = items.confirm(buyer, Db.text(draft, "id"), 1, Json.id());
    aftersales.review(admin, Db.text(c, "id"), true, "核验通过");
    return Db.text(c, "id");
  }

  void settle(String caseId) {
    var c = db.one("select * from action_command where case_id=?", caseId);
    commands.dispatch(Db.text(c, "id"));
    if (Db.number(c, "amountMinor") > 0) {
      var r = db.one("select * from refund_order where command_id=?", c.get("id"));
      payments.executeRefund(Db.text(r, "id"));
      payments.executeRefund(Db.text(r, "id"));
    }
    commands.outcome(
        "mall-test-" + c.get("id"),
        Db.text(c, "id"),
        "SUCCEEDED",
        Db.number(c, "amountMinor"),
        Db.text(c, "externalId"));
  }

  @Test
  void newOrderHasImmutableSnapshotsAndServerAllocatedAmounts() {
    String a = sku(10, 1001), b = sku(10, 2002);
    checkout.savePolicy(admin, new CheckoutService.PolicyInput(101, 0, 1000, 113, 0));
    var q =
        checkout.quote(
            buyer,
            new CheckoutService.Input(
                address, List.of(new CheckoutService.Line(a, 2), new CheckoutService.Line(b, 1))));
    String key = Json.id();
    var o = orders.create(buyer, Db.text(q, "id"), key);
    String id = Db.text(o, "id");
    assertEquals(o, orders.create(buyer, Db.text(q, "id"), key));
    assertEquals(3992, Db.number(o, "totalMinor"));
    assertEquals(3992, db.count("select sum(paid_minor) from order_item where order_id=?", id));
    assertEquals(0, Db.number(o, "paidMinor"));
    assertEquals(2, db.count("select reserved from inventory_stock where sku_id=?", a));
    addresses.save(buyer, address, new AddressService.Input("新收件人", "13900139000", "上海", "新地址"));
    catalog.updateSku(admin, a, 9999, "ON_SALE", 1);
    assertTrue(orders.detail(buyer, id).get("address").toString().contains("测试收件人"));
    assertEquals(
        1001,
        db.count("select unit_price_minor from order_item where order_id=? and sku_id=?", id, a));
    assertFalse(commerce.order(buyer, id).containsKey("addressJson"));
    assertFalse(commerce.orders(buyer).getFirst().containsKey("addressJson"));
  }

  @Test
  void scopeAndAuthorizationApplyToEveryBusinessEntry() {
    String s = sku(2, 1234);
    var o = order(s, 1);
    String id = Db.text(o, "id");
    assertThrows(Problem.class, () -> orders.detail(buyer2, id));
    assertThrows(Problem.class, () -> payments.create(buyer2, id));
    assertThrows(Problem.class, () -> orders.detail(identities.inShop(buyer, "shop-demo-2"), id));
    assertThrows(Problem.class, () -> addresses.get(buyer2, address));
    assertThrows(Problem.class, () -> cart.set(identities.byId("outsider"), s, 1));
    assertThrows(Problem.class, () -> inventory.adjust(support, s, 1, Json.id()));
    assertThrows(Problem.class, () -> fulfillment.ship(support, id, "SF", "A", Json.id()));
    assertThrows(Problem.class, () -> orders.create(support, "x", Json.id()));
  }

  @Test
  void quotePriceVersionExpiryAndOffSaleAreEnforced() {
    String s = sku(3, 1000);
    var q = quote(s, 1);
    catalog.updateSku(admin, s, 1001, "ON_SALE", 1);
    assertThrows(Problem.class, () -> orders.create(buyer, Db.text(q, "id"), Json.id()));
    var fresh = quote(s, 1);
    db.update("update checkout_quote set expires_at=0 where id=?", fresh.get("id"));
    assertThrows(Problem.class, () -> orders.create(buyer, Db.text(fresh, "id"), Json.id()));
    catalog.updateSku(admin, s, 1001, "OFF_SALE", 2);
    assertThrows(Problem.class, () -> quote(s, 1));
    assertEquals(0, db.count("select reserved from inventory_stock where sku_id=?", s));
  }

  @Test
  void multiSkuFailureRollsBackEveryReservationAndOrder() {
    String a = sku(2, 1000), b = sku(1, 1000);
    var q =
        checkout.quote(
            buyer,
            new CheckoutService.Input(
                address, List.of(new CheckoutService.Line(a, 1), new CheckoutService.Line(b, 1))));
    inventory.adjust(admin, b, -1, Json.id());
    long before = db.count("select count(*) from shop_order");
    assertThrows(Problem.class, () -> orders.create(buyer, Db.text(q, "id"), Json.id()));
    assertEquals(before, db.count("select count(*) from shop_order"));
    assertEquals(0, db.count("select reserved from inventory_stock where sku_id=?", a));
  }

  @Test
  void lastUnitCanOnlyBeReservedByOneBuyer() throws Exception {
    String s = sku(1, 500);
    String address2 =
        Db.text(
            addresses.save(
                buyer2, null, new AddressService.Input("买家二", "13800138001", "杭州", "二号路")),
            "id");
    var q1 = quote(s, 1);
    var q2 =
        checkout.quote(
            buyer2, new CheckoutService.Input(address2, List.of(new CheckoutService.Line(s, 1))));
    var start = new CountDownLatch(1);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var first =
          pool.submit(
              () -> {
                start.await();
                try {
                  orders.create(buyer, Db.text(q1, "id"), Json.id());
                  return true;
                } catch (Problem e) {
                  return false;
                }
              });
      var second =
          pool.submit(
              () -> {
                start.await();
                try {
                  orders.create(buyer2, Db.text(q2, "id"), Json.id());
                  return true;
                } catch (Problem e) {
                  return false;
                }
              });
      start.countDown();
      assertNotEquals(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
    }
    assertEquals(1, db.count("select reserved from inventory_stock where sku_id=?", s));
  }

  @Test
  void unpaidCancellationAndTimeoutReleaseExactlyOnce() {
    String s = sku(3, 500);
    String id = Db.text(order(s, 2), "id");
    payments.create(buyer, id);
    orders.cancel(buyer, id);
    orders.cancel(buyer, id);
    assertEquals(0, db.count("select reserved from inventory_stock where sku_id=?", s));
    assertEquals(3, db.count("select on_hand from inventory_stock where sku_id=?", s));
    assertEquals(
        1,
        db.count(
            "select count(*) from inventory_ledger where sku_id=? and operation='RELEASE'", s));
    assertEquals("CLOSED", payments.operate(buyer, id, "submit").get("status"));
    String next = Db.text(order(s, 1), "id");
    db.update("update shop_order set expires_at=0 where id=?", next);
    payments.expire(next);
    assertEquals("CANCELLED", orders.detail(buyer, next).get("status"));
  }

  @Test
  void paymentShipmentAndBuyerReceiptAreIdempotent() {
    String s = sku(5, 1000);
    String id = Db.text(order(s, 2), "id");
    assertThrows(Problem.class, () -> fulfillment.ship(admin, id, "SF", "001", Json.id()));
    pay(id);
    payments.operate(buyer, id, "submit");
    assertThrows(Problem.class, () -> orders.cancel(buyer, id));
    assertEquals(2000, Db.number(orders.detail(buyer, id), "paidMinor"));
    assertEquals(2, db.count("select reserved from inventory_stock where sku_id=?", s));
    fulfillment.ship(admin, id, "SF", "001", Json.id());
    fulfillment.ship(admin, id, "SF", "001", Json.id());
    assertEquals(3, db.count("select on_hand from inventory_stock where sku_id=?", s));
    assertEquals(0, db.count("select reserved from inventory_stock where sku_id=?", s));
    assertThrows(Problem.class, () -> fulfillment.received(buyer2, id));
    fulfillment.received(buyer, id);
    fulfillment.received(buyer, id);
    assertEquals("DELIVERED", orders.detail(buyer, id).get("status"));
    assertEquals(
        2,
        db.count(
            "select count(*) from shipment_event where shipment_id=(select id from shipment where"
                + " order_id=?)",
            id));
  }

  @Test
  void newMallPartialRefundRequiresPaymentFactAndConservesRemainder() {
    String s = sku(10, 1001);
    String id = Db.text(order(s, 3), "id");
    deliver(id);
    String item = id + "-1";
    String c = approve(id, "PARTIAL_REFUND", item, 1);
    var cmd = db.one("select * from action_command where case_id=?", c);
    commands.dispatch(Db.text(cmd, "id"));
    assertThrows(
        Problem.class,
        () ->
            commands.outcome(
                Json.id(), Db.text(cmd, "id"), "SUCCEEDED", 1001, Db.text(cmd, "externalId")));
    settle(c);
    assertEquals(1001, db.count("select refunded_minor from payment_order where order_id=?", id));
    String remaining = approve(id, "PARTIAL_REFUND", item, 2);
    settle(remaining);
    assertEquals(3003, Db.number(orders.detail(buyer, id), "refundedMinor"));
    assertEquals(3003, db.count("select refunded_minor from payment_order where order_id=?", id));
    assertEquals("FULL", orders.detail(buyer, id).get("refundStatus"));
    assertEquals(7, db.count("select on_hand from inventory_stock where sku_id=?", s));
  }

  @Test
  void paidCancellationRefundReleasesOriginalReservation() {
    String s = sku(5, 1500);
    String id = Db.text(order(s, 2), "id");
    pay(id);
    var d = aftersales.prepare(buyer, null, id, "未发货取消", Json.id());
    var c = aftersales.confirm(buyer, Db.text(d, "id"), 1, Json.id());
    aftersales.review(admin, Db.text(c, "id"), true, "同意");
    settle(Db.text(c, "id"));
    assertEquals("CANCELLED", orders.detail(buyer, id).get("status"));
    assertEquals(0, db.count("select reserved from inventory_stock where sku_id=?", s));
    assertEquals(5, db.count("select on_hand from inventory_stock where sku_id=?", s));
  }

  @Test
  void replacementUsesSkuStockAndDoesNotCreateZeroMoneyRefund() {
    String s = sku(4, 1000);
    String id = Db.text(order(s, 1), "id");
    deliver(id);
    String c = approve(id, "REPLACEMENT", id + "-1", 1);
    settle(c);
    assertEquals(
        0,
        db.count(
            "select count(*) from refund_order where command_id in (select id from action_command"
                + " where case_id=?)",
            c));
    replacements.ship(admin, c, "测试物流", "REP-001");
    replacements.ship(admin, c, "测试物流", "REP-001");
    assertEquals(2, db.count("select on_hand from inventory_stock where sku_id=?", s));
    replacements.received(buyer, c);
    assertEquals("COMPLETED", db.one("select * from aftersale_case where id=?", c).get("status"));
  }

  @Test
  void cartAndInventoryAdjustmentArePersistentAndIdempotent() {
    String s = sku(5, 300);
    cart.set(buyer, s, 2);
    cart.set(buyer, s, 3);
    assertEquals(
        3,
        Db.number(
            cart.list(buyer).stream()
                .filter(i -> s.equals(i.get("skuId")))
                .findFirst()
                .orElseThrow(),
            "quantity"));
    String key = Json.id();
    inventory.adjust(admin, s, 2, key);
    inventory.adjust(admin, s, 2, key);
    assertEquals(7, db.count("select on_hand from inventory_stock where sku_id=?", s));
    assertThrows(Problem.class, () -> inventory.adjust(admin, s, 3, key));
    var q = quote(s, 3);
    orders.create(buyer, Db.text(q, "id"), Json.id());
    assertTrue(cart.list(buyer).stream().noneMatch(i -> s.equals(i.get("skuId"))));
  }

  @Test
  void simultaneousPaymentAndCancellationPreserveInventoryInvariant() throws Exception {
    String s = sku(2, 500), id = Db.text(order(s, 1), "id");
    payments.create(buyer, id);
    var start = new CountDownLatch(1);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var pay =
          pool.submit(
              () -> {
                start.await();
                try {
                  payments.operate(buyer, id, "submit");
                } catch (Problem ignored) {
                }
                return true;
              });
      var cancel =
          pool.submit(
              () -> {
                start.await();
                try {
                  orders.cancel(buyer, id);
                } catch (Problem ignored) {
                }
                return true;
              });
      start.countDown();
      pay.get(15, TimeUnit.SECONDS);
      cancel.get(15, TimeUnit.SECONDS);
    }
    var o = orders.detail(buyer, id);
    if (o.get("status").equals("PAID")) {
      assertEquals(500, Db.number(o, "paidMinor"));
      assertEquals(1, db.count("select reserved from inventory_stock where sku_id=?", s));
    } else {
      assertEquals("CANCELLED", o.get("status"));
      assertEquals(0, Db.number(o, "paidMinor"));
      assertEquals(0, db.count("select reserved from inventory_stock where sku_id=?", s));
    }
    assertEquals(2, db.count("select on_hand from inventory_stock where sku_id=?", s));
  }
}
