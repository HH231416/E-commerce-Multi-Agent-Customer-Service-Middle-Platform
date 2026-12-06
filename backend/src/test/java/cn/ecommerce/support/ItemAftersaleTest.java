package cn.ecommerce.support;

import static org.junit.jupiter.api.Assertions.*;

import cn.ecommerce.support.aftersale.*;
import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:item-aftersale;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
      "platform.workers-enabled=false",
      "platform.sandbox-password=Item-local-test!"
    })
@ActiveProfiles("test")
class ItemAftersaleTest {
  @DynamicPropertySource
  static void database(DynamicPropertyRegistry r) {
    String url = System.getenv("TEST_ITEM_DATABASE_URL");
    if (url != null) {
      if (!url.contains("support_verify_items"))
        throw new IllegalArgumentException("订单项测试必须使用隔离数据库 support_verify_items");
      r.add("spring.datasource.url", () -> url);
      r.add("spring.datasource.username", () -> System.getenv("TEST_DATABASE_USER"));
      r.add("spring.datasource.password", () -> System.getenv("TEST_DATABASE_PASSWORD"));
    }
  }

  @Autowired Db db;
  @Autowired IdentityService identity;
  @Autowired ItemAftersaleService items;
  @Autowired AftersaleService aftersales;
  @Autowired CommandService commands;
  @Autowired ReplacementService replacements;
  Actor buyer, admin;

  @BeforeEach
  void fixture() {
    buyer = identity.byId("buyer");
    admin = identity.byId("admin");
    for (String t :
        List.of(
            "replacement_delivery",
            "inbound_event",
            "outbox_event",
            "action_command",
            "aftersale_case",
            "aftersale_draft")) db.update("delete from " + t);
    db.update(
        "update shop_order set"
            + " refunded_minor=0,reserved_minor=0,status='DELIVERED',signed_at=?,version=1 where"
            + " id='EC10003'",
        Json.now());
    db.update(
        "update order_item set"
            + " quantity=3,paid_minor=29900,refunded_minor=0,reserved_minor=0,serviced_quantity=0,reserved_quantity=0"
            + " where order_id='EC10003'");
  }

  Map<String, Object> create(String operation, int quantity) {
    var d =
        items.prepare(
            buyer,
            null,
            "EC10003",
            operation,
            List.of(new ItemAftersaleService.Selection("EC10003-1", quantity)),
            "用户说明",
            Json.id());
    return aftersales.confirm(buyer, Db.text(d, "id"), 1, Json.id());
  }

  void complete(Map<String, Object> c) {
    aftersales.review(admin, Db.text(c, "id"), true, "审核通过");
    var cmd = db.one("select * from action_command where case_id=?", c.get("id"));
    commands.dispatch(Db.text(cmd, "id"));
    commands.outcome(
        Json.id(),
        Db.text(cmd, "id"),
        "SUCCEEDED",
        Db.number(cmd, "amountMinor"),
        Db.text(cmd, "externalId"));
  }

  @Test
  void partialRefundConservesRemainder() {
    var first = create("PARTIAL_REFUND", 1);
    assertEquals(9966, Db.number(first, "amountMinor"));
    complete(first);
    assertEquals("DELIVERED", identity.order(buyer, "EC10003", false).get("status"));
    var second = create("PARTIAL_REFUND", 2);
    assertEquals(19934, Db.number(second, "amountMinor"));
    complete(second);
    assertEquals(29900, db.count("select refunded_minor from shop_order where id='EC10003'"));
    assertEquals("REFUNDED", identity.order(buyer, "EC10003", false).get("status"));
    assertThrows(Problem.class, () -> create("PARTIAL_REFUND", 1));
  }

  @Test
  void replacementNeedsShipmentAndBuyerReceipt() {
    long stock = db.count("select stock from product where id='P1001'");
    var c = create("REPLACEMENT", 1);
    assertEquals(0, Db.number(c, "amountMinor"));
    complete(c);
    assertEquals("WAITING_SHIPMENT", aftersales.detail(buyer, Db.text(c, "id")).get("status"));
    assertThrows(Problem.class, () -> replacements.received(buyer, Db.text(c, "id")));
    replacements.ship(admin, Db.text(c, "id"), "顺丰", "SFREPLACE1001");
    replacements.ship(admin, Db.text(c, "id"), "顺丰", "SFREPLACE1001");
    assertEquals(stock - 1, db.count("select stock from product where id='P1001'"));
    replacements.received(buyer, Db.text(c, "id"));
    replacements.received(buyer, Db.text(c, "id"));
    assertEquals("COMPLETED", aftersales.detail(buyer, Db.text(c, "id")).get("status"));
    assertEquals(0, db.count("select refunded_minor from shop_order where id='EC10003'"));
  }

  @Test
  void exchangeMustReceiveReturnBeforeReship() {
    var c = create("EXCHANGE", 1);
    aftersales.review(admin, Db.text(c, "id"), true, "先退回再换货");
    assertEquals(0, db.count("select count(*) from action_command where case_id=?", c.get("id")));
    aftersales.receiveReturn(admin, Db.text(c, "id"));
    var cmd = db.one("select * from action_command where case_id=?", c.get("id"));
    commands.dispatch(Db.text(cmd, "id"));
    commands.outcome(Json.id(), Db.text(cmd, "id"), "SUCCEEDED", 0, Db.text(cmd, "externalId"));
    assertEquals("WAITING_SHIPMENT", aftersales.detail(buyer, Db.text(c, "id")).get("status"));
  }

  @Test
  void rejectionReleasesQuantityAndMoney() {
    var c = create("PARTIAL_REFUND", 1);
    aftersales.review(admin, Db.text(c, "id"), false, "材料待补充");
    assertEquals(0, db.count("select reserved_quantity from order_item where id='EC10003-1'"));
    assertEquals(0, db.count("select reserved_minor from shop_order where id='EC10003'"));
    assertNotNull(create("PARTIAL_REFUND", 1));
  }

  @Test
  void activeWholeAndItemCasesCannotOverlap() {
    var d = aftersales.prepare(buyer, null, "EC10003", "整单申请", Json.id());
    aftersales.confirm(buyer, Db.text(d, "id"), 1, Json.id());
    assertThrows(Problem.class, () -> create("REPLACEMENT", 1));
  }

  @Test
  void completedItemPreventsWholeRefundBypass() {
    var c = create("PARTIAL_REFUND", 1);
    complete(c);
    assertThrows(
        Problem.class, () -> aftersales.prepare(buyer, null, "EC10003", "整单申请", Json.id()));
  }

  @Test
  void prepareReplayKeepsOriginalQuoteAfterConfirmation() {
    String key = Json.id();
    var input = List.of(new ItemAftersaleService.Selection("EC10003-1", 1));
    var draft = items.prepare(buyer, null, "EC10003", "PARTIAL_REFUND", input, "说明", key);
    var c = aftersales.confirm(buyer, Db.text(draft, "id"), 1, Json.id());
    complete(c);
    assertEquals(
        draft.get("id"),
        items.prepare(buyer, null, "EC10003", "PARTIAL_REFUND", input, "说明", key).get("id"));
  }
}
