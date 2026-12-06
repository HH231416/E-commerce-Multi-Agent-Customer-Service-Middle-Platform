package cn.ecommerce.support;

import static org.junit.jupiter.api.Assertions.*;

import cn.ecommerce.support.aftersale.*;
import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.integration.*;
import cn.ecommerce.support.shared.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 本地 HTTP 契约验证，绝不代表第三方平台验收。 */
@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:commerce-contract;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
      "platform.workers-enabled=false",
      "platform.sandbox-password=Contract-test-only!",
      "platform.commerce.mode=http",
      "platform.commerce.token=contract-local-placeholder"
    })
@ActiveProfiles("test")
class CommerceContractTest {
  static final HttpServer SERVER;
  static final ExecutorService WORKERS = Executors.newVirtualThreadPerTaskExecutor();
  static volatile boolean wrongAmount, expired, foreign, disconnect;
  static volatile boolean pending;
  static volatile String operation = "PARTIAL_REFUND";
  static volatile Map<String, Object> command;
  static final AtomicInteger writes = new AtomicInteger(), queries = new AtomicInteger();

  static {
    try {
      SERVER = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      SERVER.setExecutor(WORKERS);
      SERVER.createContext(
          "/",
          e -> {
            assertEquals(
                "Bearer contract-local-placeholder",
                e.getRequestHeaders().getFirst("Authorization"));
            assertEquals("demo", e.getRequestHeaders().getFirst("X-Tenant-Id"));
            String path = e.getRequestURI().getPath();
            Map<String, Object> response;
            if (path.equals("/orders")) {
              response =
                  Map.of(
                      "items",
                      List.of(
                          Map.of(
                              "tenantId",
                              foreign ? "foreign" : "demo",
                              "shopId",
                              "shop-demo",
                              "customerId",
                              "buyer",
                              "id",
                              "REMOTE1001")));
            } else if (path.equals("/orders/REMOTE1001")) {
              response =
                  new HashMap<>(
                      Map.of(
                          "id",
                          "REMOTE1001",
                          "tenantId",
                          "demo",
                          "shopId",
                          "shop-demo",
                          "customerId",
                          "buyer",
                          "productId",
                          "REMOTE-P1",
                          "productName",
                          "远程测试商品",
                          "status",
                          "DELIVERED",
                          "paidMinor",
                          29900,
                          "refundedMinor",
                          0,
                          "currency",
                          "CNY"));
              response.put("version", 1);
              response.put("signedAt", Json.now());
              response.put(
                  "items",
                  List.of(
                      Map.of(
                          "id",
                          "REMOTE1001-1",
                          "productId",
                          "REMOTE-P1",
                          "quantity",
                          3,
                          "paidMinor",
                          29900,
                          "refundedMinor",
                          0,
                          "servicedQuantity",
                          0)));
            } else if (path.endsWith("/aftersale-quotes")
                || path.equals("/aftersale-quotes/quote-1"))
              response =
                  Map.of(
                      "eligible",
                      true,
                      "quoteId",
                      "quote-1",
                      "expiresAt",
                      Json.now() + (expired ? -1000 : 900000),
                      "orderVersion",
                      1,
                      "currency",
                      "CNY",
                      "amountMinor",
                      wrongAmount ? 1 : operation.equals("REPLACEMENT") ? 0 : 9966);
            else if (path.endsWith("/delivery")) {
              var shipment =
                  Json.map(new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
              assertEquals(
                  "delivery-" + command.get("externalId"),
                  e.getRequestHeaders().getFirst("Idempotency-Key"));
              response =
                  Map.of(
                      "status",
                      "SHIPPED",
                      "carrier",
                      shipment.get("carrier"),
                      "trackingNo",
                      shipment.get("trackingNo"));
            } else if (path.endsWith("/received")) {
              assertEquals("buyer", e.getRequestHeaders().getFirst("X-Actor-Id"));
              response = Map.of("status", "DELIVERED");
            } else if (path.equals("/aftersale-commands")) {
              writes.incrementAndGet();
              command =
                  Json.map(new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
              assertEquals(
                  command.get("externalId"), e.getRequestHeaders().getFirst("Idempotency-Key"));
              if (disconnect) {
                e.close();
                return;
              }
              response = result();
            } else {
              queries.incrementAndGet();
              response = result();
            }
            byte[] bytes = Json.write(response).getBytes(StandardCharsets.UTF_8);
            e.getResponseHeaders().set("Content-Type", "application/json");
            e.sendResponseHeaders(200, bytes.length);
            e.getResponseBody().write(bytes);
            e.close();
          });
      SERVER.start();
    } catch (Exception ex) {
      throw new ExceptionInInitializerError(ex);
    }
  }

  static Map<String, Object> result() {
    return Map.of(
        "externalId",
        command.get("externalId"),
        "amountMinor",
        command.get("amountMinor"),
        "currency",
        "CNY",
        "status",
        pending ? "PROCESSING" : "SUCCEEDED");
  }

  @DynamicPropertySource
  static void config(DynamicPropertyRegistry r) {
    r.add("platform.commerce.base-url", () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
  }

  @Autowired Db db;
  @Autowired IdentityService identity;
  @Autowired RemoteAftersaleService remote;
  @Autowired AftersaleService aftersales;
  @Autowired CommandDispatcher dispatcher;
  @Autowired CommerceService commerce;
  @Autowired ReplacementService replacement;

  @BeforeEach
  void reset() {
    wrongAmount = false;
    expired = false;
    foreign = false;
    disconnect = false;
    writes.set(0);
    queries.set(0);
    command = null;
    operation = "PARTIAL_REFUND";
    pending = false;
    for (String table :
        List.of(
            "replacement_delivery",
            "inbound_event",
            "outbox_event",
            "action_command",
            "aftersale_case",
            "aftersale_draft")) db.update("delete from " + table);
    db.update("delete from order_item where order_id='REMOTE1001'");
    db.update("delete from shop_order where id='REMOTE1001'");
  }

  @AfterAll
  static void stop() {
    SERVER.stop(0);
    WORKERS.shutdownNow();
  }

  Map<String, Object> prepare() {
    return remote.prepare(
        identity.byId("buyer"),
        null,
        "REMOTE1001",
        operation,
        List.of(new ItemAftersaleService.Selection("REMOTE1001-1", 1)),
        "测试退款",
        Json.id());
  }

  @Test
  void mismatchedQuoteRollsBackDraft() {
    wrongAmount = true;
    assertThrows(Problem.class, this::prepare);
    assertEquals(0, db.count("select count(*) from aftersale_draft"));
  }

  @Test
  void expiredQuoteCannotBeConfirmed() {
    var d = prepare();
    expired = true;
    assertThrows(
        Problem.class,
        () -> remote.confirm(identity.byId("buyer"), Db.text(d, "id"), 1, Json.id()));
    assertEquals(0, db.count("select reserved_minor from shop_order where id='REMOTE1001'"));
  }

  @Test
  void lostExecuteResponseQueriesOriginalBusinessIdWithoutResubmit() {
    var d = prepare();
    var c = remote.confirm(identity.byId("buyer"), Db.text(d, "id"), 1, Json.id());
    aftersales.review(identity.byId("admin"), Db.text(c, "id"), true, "核验通过");
    String id = Db.text(db.one("select id from action_command where case_id=?", c.get("id")), "id");
    disconnect = true;
    dispatcher.dispatch(id);
    assertEquals(
        "UNKNOWN", db.one("select status from action_command where id=?", id).get("status"));
    dispatcher.dispatch(id);
    dispatcher.dispatch(id);
    assertEquals(1, writes.get());
    assertEquals(1, queries.get());
    assertEquals(
        "COMPLETED", aftersales.detail(identity.byId("buyer"), Db.text(c, "id")).get("status"));
    assertEquals(9966, db.count("select refunded_minor from shop_order where id='REMOTE1001'"));
  }

  @Test
  void remoteListCannotExposeOtherTenant() {
    foreign = true;
    assertThrows(Problem.class, () -> commerce.orders(identity.byId("buyer")));
  }

  @Test
  void fractionalAndMissingAmountsAreRejected() {
    assertThrows(
        Problem.class, () -> CommerceConnector.integer(Map.of("amountMinor", 12.5), "amountMinor"));
    assertThrows(Problem.class, () -> CommerceConnector.integer(Map.of(), "amountMinor"));
    assertEquals(29900, CommerceConnector.integer(Map.of("amountMinor", 29900L), "amountMinor"));
  }

  @Test
  void remoteReplacementUsesOmsShipmentWithoutLocalStockDebit() {
    operation = "REPLACEMENT";
    var buyer = identity.byId("buyer");
    var admin = identity.byId("admin");
    var d = prepare();
    var c = remote.confirm(buyer, Db.text(d, "id"), 1, Json.id());
    aftersales.review(admin, Db.text(c, "id"), true, "补发核验");
    String id = Db.text(db.one("select id from action_command where case_id=?", c.get("id")), "id");
    dispatcher.dispatch(id);
    assertEquals(0, db.count("select stock from product where id='REMOTE-P1'"));
    replacement.ship(admin, Db.text(c, "id"), "顺丰", "SF-REMOTE-1001");
    replacement.ship(admin, Db.text(c, "id"), "顺丰", "SF-REMOTE-1001");
    replacement.received(buyer, Db.text(c, "id"));
    replacement.received(buyer, Db.text(c, "id"));
    assertEquals("COMPLETED", aftersales.detail(buyer, Db.text(c, "id")).get("status"));
    assertEquals(0, db.count("select stock from product where id='REMOTE-P1'"));
    assertEquals(1, db.count("select serviced_quantity from order_item where id='REMOTE1001-1'"));
  }

  @Test
  void repeatedPendingQueriesEnterDeadQueueAndRetainQuota() {
    var buyer = identity.byId("buyer");
    var d = prepare();
    var c = remote.confirm(buyer, Db.text(d, "id"), 1, Json.id());
    aftersales.review(identity.byId("admin"), Db.text(c, "id"), true, "核验");
    String id = Db.text(db.one("select id from action_command where case_id=?", c.get("id")), "id");
    pending = true;
    for (int i = 0; i < 20; i++) dispatcher.dispatch(id);
    assertEquals(
        "DEAD", db.one("select status from outbox_event where aggregate_id=?", id).get("status"));
    assertEquals(9966, db.count("select reserved_minor from shop_order where id='REMOTE1001'"));
    assertEquals(1, writes.get());
    pending = false;
    dispatcher.dispatch(id);
    assertEquals("COMPLETED", aftersales.detail(buyer, Db.text(c, "id")).get("status"));
  }

  @Test
  void localMallOrderKeepsAuthorityWhenExternalOmsIsEnabled() {
    var buyer = identity.byId("buyer");
    db.update(
        "update shop_order set source_system='LOCAL_MALL',address_json=? where id='EC10001'",
        Json.write(Map.of("phone", "13800138000", "street", "不向Agent暴露")));
    try {
      assertFalse(remote.remote("EC10001"));
      assertEquals("LOCAL_MALL", commerce.order(buyer, "EC10001").get("sourceSystem"));
      assertFalse(commerce.order(buyer, "EC10001").containsKey("addressJson"));
      assertEquals("LOCAL", commerce.logistics(buyer, "EC10001").get("source"));
      assertTrue(commerce.orders(buyer).stream().anyMatch(o -> "EC10001".equals(o.get("id"))));
      assertTrue(commerce.orders(buyer).stream().anyMatch(o -> "REMOTE1001".equals(o.get("id"))));
      var d = aftersales.prepare(buyer, null, "EC10001", "本地订单取消", Json.id());
      var c = aftersales.confirm(buyer, Db.text(d, "id"), 1, Json.id());
      aftersales.review(identity.byId("admin"), Db.text(c, "id"), true, "核验");
      var command = db.one("select * from action_command where case_id=?", c.get("id"));
      assertThrows(Problem.class, () -> dispatcher.dispatch(Db.text(command, "id")));
      assertEquals(0, writes.get());
    } finally {
      db.update("update shop_order set source_system='LEGACY',reserved_minor=0 where id='EC10001'");
    }
  }
}
