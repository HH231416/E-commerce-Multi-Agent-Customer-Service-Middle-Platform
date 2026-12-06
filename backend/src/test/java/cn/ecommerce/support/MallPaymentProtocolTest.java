package cn.ecommerce.support;

import static org.junit.jupiter.api.Assertions.*;

import cn.ecommerce.support.aftersale.*;
import cn.ecommerce.support.commerce.catalog.CatalogService;
import cn.ecommerce.support.commerce.checkout.CheckoutService;
import cn.ecommerce.support.commerce.customer.AddressService;
import cn.ecommerce.support.commerce.fulfillment.FulfillmentService;
import cn.ecommerce.support.commerce.order.MallOrderService;
import cn.ecommerce.support.commerce.payment.*;
import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.*;

/** 使用本地有签名的支付协议桩，不连接支付机构，不产生真实资金交易。 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "platform.workers-enabled=false",
      "platform.sandbox-password=Protocol-Test-Only-2026!",
      "platform.model.enabled=false",
      "platform.knowledge.mode=local",
      "platform.payment.mode=http",
      "platform.payment.merchant-id=test-merchant",
      "platform.payment.secret=Local-protocol-test-signing-key-2026-only"
    })
@ActiveProfiles("test")
class MallPaymentProtocolTest {
  static final String SECRET = "Local-protocol-test-signing-key-2026-only";
  static HttpServer gateway;
  static final AtomicReference<String> responseStatus = new AtomicReference<>("PENDING");
  static final AtomicBoolean badSignature = new AtomicBoolean(false),
      badAmount = new AtomicBoolean(false);
  static final List<String> operations = Collections.synchronizedList(new ArrayList<>());

  static {
    try {
      gateway = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      gateway.createContext(
          "/",
          exchange -> {
            String
                raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8),
                timestamp = exchange.getRequestHeaders().getFirst("X-Payment-Timestamp");
            assertEquals(
                sign(timestamp + "." + raw),
                exchange.getRequestHeaders().getFirst("X-Payment-Signature"));
            var request = Json.map(raw);
            String path = exchange.getRequestURI().getPath();
            operations.add(path);
            boolean refund = path.startsWith("/refunds/");
            String status =
                refund ? "SUCCEEDED" : path.endsWith("/close") ? "CLOSED" : responseStatus.get();
            var result = new LinkedHashMap<String, Object>();
            result.put("merchantId", request.get("merchantId"));
            result.put("paymentId", request.get("paymentId"));
            if (refund) result.put("refundId", request.get("refundId"));
            result.put(
                "amountMinor",
                ((Number) request.get(refund ? "refundAmountMinor" : "amountMinor")).longValue()
                    + (badAmount.get() ? 1 : 0));
            result.put("currency", request.get("currency"));
            result.put("status", status);
            result.put(
                "providerId",
                "protocol-" + (refund ? request.get("refundId") : request.get("paymentId")));
            result.put("checkoutUrl", "https://checkout.example.invalid/test");
            String body = Json.write(result), stamp = Long.toString(Json.now());
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.getResponseHeaders().set("X-Payment-Timestamp", stamp);
            exchange
                .getResponseHeaders()
                .set(
                    "X-Payment-Signature",
                    badSignature.get() ? "invalid" : sign(stamp + "." + body));
            exchange.sendResponseHeaders(200, bytes.length);
            try (var out = exchange.getResponseBody()) {
              out.write(bytes);
            }
          });
      gateway.start();
    } catch (Exception e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  @DynamicPropertySource
  static void config(DynamicPropertyRegistry r) {
    r.add(
        "spring.datasource.url",
        () -> "jdbc:h2:mem:mall-protocol;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
    r.add("platform.payment.base-url", () -> "http://127.0.0.1:" + gateway.getAddress().getPort());
  }

  @Autowired Db db;
  @Autowired IdentityService identities;
  @Autowired CatalogService catalog;
  @Autowired AddressService addresses;
  @Autowired CheckoutService checkout;
  @Autowired MallOrderService orders;
  @Autowired PaymentService payments;
  @Autowired PaymentGateway adapter;
  @Autowired FulfillmentService fulfillment;
  @Autowired ItemAftersaleService items;
  @Autowired AftersaleService aftersales;
  @Autowired CommandService commands;
  @LocalServerPort int port;
  Actor buyer, admin;
  String order, payment, sku;

  @BeforeEach
  void setup() {
    badSignature.set(false);
    badAmount.set(false);
    responseStatus.set("PENDING");
    operations.clear();
    buyer = identities.byId("buyer");
    admin = identities.byId("admin");
    String address =
        Db.text(
            addresses.save(
                buyer, null, new AddressService.Input("协议测试", "13800138000", "杭州", "测试路")),
            "id");
    var p =
        catalog.create(
            admin,
            new CatalogService.ProductInput(
                "渠道协议商品",
                "本地协议验证",
                null,
                List.of(new CatalogService.SkuInput(Json.id(), "标准款", 1234, 5))));
    sku = Db.text(db.one("select * from product_sku where product_id=?", p.get("id")), "id");
    var q =
        checkout.quote(
            buyer, new CheckoutService.Input(address, List.of(new CheckoutService.Line(sku, 1))));
    order = Db.text(orders.create(buyer, Db.text(q, "id"), Json.id()), "id");
    payment = Db.text(payments.create(buyer, order), "id");
  }

  @AfterAll
  static void stop() {
    gateway.stop(0);
  }

  static String sign(String value) {
    try {
      Mac m = Mac.getInstance("HmacSHA256");
      m.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return HexFormat.of().formatHex(m.doFinal(value.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  Map<String, Object> event(String status, String event) {
    return new LinkedHashMap<>(
        Map.of(
            "merchantId",
            "test-merchant",
            "paymentId",
            payment,
            "amountMinor",
            1234,
            "currency",
            "CNY",
            "status",
            status,
            "providerId",
            "protocol-" + payment,
            "eventId",
            event));
  }

  void notify(Map<String, Object> event) {
    String body = Json.write(event), stamp = Long.toString(Json.now());
    payments.callback(stamp, sign(stamp + "." + body), body);
  }

  @Test
  void signedSubmitQueryAndOutOfOrderCallbackAreIdempotent() {
    payments.operate(buyer, order, "submit");
    assertEquals(
        "PENDING", db.one("select * from payment_order where id=?", payment).get("status"));
    assertEquals(0, Db.number(orders.detail(buyer, order), "paidMinor"));
    responseStatus.set("PAID");
    payments.operate(buyer, order, "query");
    var paid = event("PAID", Json.id());
    notify(paid);
    notify(paid);
    notify(event("PENDING", Json.id()));
    notify(event("CLOSED", Json.id()));
    assertEquals("PAID", orders.detail(buyer, order).get("status"));
    assertEquals(1234, Db.number(orders.detail(buyer, order), "paidMinor"));
    assertEquals(1, db.count("select reserved from inventory_stock where sku_id=?", sku));
  }

  @Test
  void signatureFailureAndWrongAmountKeepUnknownAndNeverResubmit() {
    badSignature.set(true);
    assertThrows(Problem.class, () -> payments.operate(buyer, order, "submit"));
    assertEquals(
        "UNKNOWN", db.one("select * from payment_order where id=?", payment).get("status"));
    badSignature.set(false);
    badAmount.set(true);
    assertThrows(Problem.class, () -> payments.operate(buyer, order, "submit"));
    badAmount.set(false);
    responseStatus.set("PAID");
    payments.operate(buyer, order, "query");
    assertEquals(1, operations.stream().filter(p -> p.endsWith("/submit")).count());
    assertEquals(2, operations.stream().filter(p -> p.endsWith("/query")).count());
    assertEquals("PAID", orders.detail(buyer, order).get("status"));
  }

  @Test
  void closeThenLatePaymentBlocksFulfillmentAndSupportsControlledRefund() {
    payments.operate(buyer, order, "submit");
    assertThrows(Problem.class, () -> orders.cancel(buyer, order));
    payments.operate(buyer, order, "close");
    assertEquals("CANCELLED", orders.detail(buyer, order).get("status"));
    assertEquals(0, db.count("select reserved from inventory_stock where sku_id=?", sku));
    notify(event("PAID", Json.id()));
    assertEquals("REVIEW", orders.detail(buyer, order).get("paymentStatus"));
    assertThrows(Problem.class, () -> fulfillment.ship(admin, order, "SF", "A", Json.id()));
    assertThrows(Problem.class, () -> payments.refundLate(buyer, payment));
    var refund = payments.refundLate(admin, payment);
    assertEquals(refund, payments.refundLate(admin, payment));
    payments.executeRefund(Db.text(refund, "id"));
    payments.executeRefund(Db.text(refund, "id"));
    assertEquals("LATE_REFUNDED", orders.detail(buyer, order).get("paymentStatus"));
    assertEquals(1234, db.count("select refunded_minor from payment_order where id=?", payment));
  }

  @Test
  void callbackChecksSignatureMerchantCurrencyReplayAndPublicHttpBoundary() throws Exception {
    String raw = Json.write(event("PAID", Json.id())), stamp = Long.toString(Json.now());
    assertThrows(Problem.class, () -> payments.callback(stamp, "bad", raw));
    assertThrows(Problem.class, () -> payments.callback("0", sign("0." + raw), raw));
    var wrong = event("PAID", Json.id());
    wrong.put("merchantId", "other");
    assertThrows(Problem.class, () -> notify(wrong));
    wrong.put("merchantId", "test-merchant");
    wrong.put("currency", "USD");
    assertThrows(Problem.class, () -> notify(wrong));
    assertEquals("UNPAID", orders.detail(buyer, order).get("paymentStatus"));
    var good = event("PAID", Json.id());
    notify(good);
    good.put("status", "CLOSED");
    assertThrows(Problem.class, () -> notify(good));
    var response =
        HttpClient.newHttpClient()
            .send(
                HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/v1/mall/payments/callback"))
                    .header("Content-Type", "application/json")
                    .header("X-Payment-Timestamp", stamp)
                    .header("X-Payment-Signature", "bad")
                    .POST(HttpRequest.BodyPublishers.ofString(raw))
                    .build(),
                HttpResponse.BodyHandlers.ofString());
    assertEquals(401, response.statusCode());
    assertTrue(response.body().contains("invalid_payment_signature"));
  }

  @Test
  void unknownRefundQueriesOriginalRefundAndOnlyThenCompletesAftersale() {
    responseStatus.set("PAID");
    payments.operate(buyer, order, "submit");
    fulfillment.ship(admin, order, "SF", "REF-TEST", Json.id());
    fulfillment.received(buyer, order);
    var draft =
        items.prepare(
            buyer,
            null,
            order,
            "PARTIAL_REFUND",
            List.of(new ItemAftersaleService.Selection(order + "-1", 1)),
            "协议测试退款",
            Json.id());
    var c = items.confirm(buyer, Db.text(draft, "id"), 1, Json.id());
    aftersales.review(admin, Db.text(c, "id"), true, "已核验");
    var command = db.one("select * from action_command where case_id=?", c.get("id"));
    commands.dispatch(Db.text(command, "id"));
    var refund = db.one("select * from refund_order where command_id=?", command.get("id"));
    String id = Db.text(refund, "id");
    badSignature.set(true);
    assertThrows(Problem.class, () -> payments.executeRefund(id));
    assertEquals(0, Db.number(orders.detail(buyer, order), "refundedMinor"));
    badSignature.set(false);
    payments.executeRefund(id);
    commands.outcome(
        Json.id(), Db.text(command, "id"), "SUCCEEDED", 1234, Db.text(command, "externalId"));
    assertEquals(
        1, operations.stream().filter(p -> p.equals("/refunds/" + id + "/submit")).count());
    assertEquals(1, operations.stream().filter(p -> p.equals("/refunds/" + id + "/query")).count());
    assertEquals("REFUNDED", orders.detail(buyer, order).get("status"));
  }
}
