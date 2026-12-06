package cn.ecommerce.support;

import static org.junit.jupiter.api.Assertions.*;

import cn.ecommerce.support.aftersale.*;
import cn.ecommerce.support.agent.*;
import cn.ecommerce.support.conversation.ConversationService;
import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.knowledge.KnowledgeService;
import cn.ecommerce.support.shared.*;
import cn.ecommerce.support.workbench.WorkbenchService;
import java.net.*;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "platform.workers-enabled=false",
      "platform.sandbox-password=Integration-test-only-2026!",
      "platform.model.enabled=false",
      "platform.knowledge.mode=local"
    })
@ActiveProfiles("test")
class PlatformIntegrationTest {
  @Autowired Db db;
  @Autowired IdentityService identities;
  @Autowired ConversationService conversations;
  @Autowired RunService runs;
  @Autowired AgentRuntime runtime;
  @Autowired WorkbenchService workbench;
  @Autowired AftersaleService aftersales;
  @Autowired CommandService commands;
  @Autowired KnowledgeService knowledge;
  @LocalServerPort int port;
  Actor buyer, buyer2, support, admin;

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry r) {
    String url =
        System.getenv()
            .getOrDefault(
                "TEST_DATABASE_URL",
                "jdbc:h2:mem:support-tests;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
    if (!url.startsWith("jdbc:h2:") && !url.contains("support_verify"))
      throw new IllegalArgumentException("集成测试必须使用独立 support_verify 数据库");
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
    if (db.count("select count(*) from shop where id='shop-demo-2'") == 0)
      db.update("insert into shop(id,tenant_id,name) values('shop-demo-2','demo','第二店铺验证夹具')");
    if (db.count(
            "select count(*) from shop_membership where account_id='buyer' and"
                + " shop_id='shop-demo-2'")
        == 0)
      db.update(
          "insert into shop_membership(account_id,tenant_id,shop_id,role)"
              + " values('buyer','demo','shop-demo-2','CUSTOMER')");
    for (String table :
        List.of(
            "replacement_delivery",
            "conversation_attachment",
            "feedback",
            "model_call",
            "tool_call",
            "run_checkpoint",
            "run_event",
            "agent_run",
            "ticket_event",
            "service_ticket",
            "handoff_request",
            "inbound_event",
            "outbox_event",
            "action_command",
            "aftersale_case",
            "aftersale_draft",
            "message",
            "conversation",
            "audit_event")) db.update("delete from " + table);
    db.update(
        "update shop_order set status=case id when 'EC10002' then 'SHIPPED' when 'EC10003' then"
            + " 'DELIVERED' else 'PAID' end,refunded_minor=0,reserved_minor=0,version=1");
    db.update(
        "update order_item set"
            + " refunded_minor=0,reserved_minor=0,serviced_quantity=0,reserved_quantity=0");
    db.update("update account set last_seen=0,capacity=3");
    db.update(
        "update knowledge_active set release_id='release-initial',version=1 where"
            + " shop_id='shop-demo'");
    db.update("delete from knowledge_release where id<>'release-initial'");
    db.update("delete from knowledge_document where id<>'policy-initial'");
    db.update("update knowledge_document set status='APPROVED' where id='policy-initial'");
    buyer = identities.byId("buyer");
    buyer2 = identities.byId("buyer2");
    support = identities.byId("support");
    admin = identities.byId("admin");
  }

  String conversation() {
    return Db.text(conversations.create(buyer, "集成验证会话"), "id");
  }

  String message(String c, String content) {
    return conversations.send(buyer, c, content, Json.id()).get("runId").toString();
  }

  Map<String, Object> draft(String c, String order) {
    return aftersales.prepare(buyer, c, order, "买家确认的售后原因", Json.id());
  }

  String confirm(Map<String, Object> d) {
    return Db.text(aftersales.confirm(buyer, Db.text(d, "id"), 1, Json.id()), "id");
  }

  @Test
  void resourceOwnershipAndMessageIdempotency() {
    String c = conversation();
    assertThrows(Problem.class, () -> conversations.detail(buyer2, c));
    assertThrows(Problem.class, () -> identities.order(buyer, "EC10004", false));
    assertThrows(Problem.class, () -> identities.order(buyer, "OTHER001", false));
    String key = Json.id();
    var first = conversations.send(buyer, c, "查询 EC10001 的物流", key);
    assertEquals(first, conversations.send(buyer, c, "查询 EC10001 的物流", key));
    assertThrows(Problem.class, () -> conversations.send(buyer, c, "不同内容", key));
    assertEquals(1, db.count("select count(*) from agent_run"));
  }

  @Test
  void runCompletesWithPersistentCursor() {
    String id = message(conversation(), "查询订单 EC10001 的物流");
    runtime.execute(runs.claim(id).orElseThrow());
    assertEquals("COMPLETED", runs.get(buyer, id).get("status"));
    var events = runs.events(id, 0);
    assertEquals("run.completed", events.getLast().get("eventType"));
    int cursor = ((Number) events.getFirst().get("sequenceNo")).intValue();
    assertEquals(events.size() - 1, runs.events(id, cursor).size());
    assertEquals(1, db.count("select count(*) from message where role='ASSISTANT'"));
  }

  @Test
  void inquiriesAndNegationsDoNotPrepareDrafts() {
    for (String question : List.of("订单 EC10001 可以退款吗？", "订单 EC10001 不要退款", "我想换货 EC10001")) {
      String id = message(conversation(), question);
      runtime.execute(runs.claim(id).orElseThrow());
    }
    assertEquals(0, db.count("select count(*) from aftersale_draft"));
    String id = message(conversation(), "我要申请取消订单 EC10001，买错了");
    runtime.execute(runs.claim(id).orElseThrow());
    assertEquals(1, db.count("select count(*) from aftersale_draft"));
  }

  @Test
  void takeoverAlsoFencesDraftCreation() {
    String c = conversation(), id = message(c, "我要申请取消订单 EC10001");
    var run = runs.claim(id).orElseThrow();
    workbench.handoff(buyer, c, "需要人工");
    assertThrows(Problem.class, () -> aftersales.prepareFromRun(buyer, run, "EC10001", "买错了"));
    assertEquals(0, db.count("select count(*) from aftersale_draft"));
  }

  @Test
  void membershipsDoNotGrantOtherShopsResources() {
    Actor second = identities.inShop(buyer, "shop-demo-2");
    assertTrue(identities.shops(buyer).size() >= 2);
    assertThrows(Problem.class, () -> identities.inShop(buyer, "shop-other"));
    assertThrows(Problem.class, () -> identities.order(second, "EC10001", false));
    String c = Db.text(conversations.create(second, "另一店铺的咨询"), "id");
    assertThrows(Problem.class, () -> conversations.detail(buyer, c));
    assertEquals("shop-demo-2", conversations.detail(second, c).get("shopId"));
  }

  @Test
  void takeoverFencesLateAiAndCapacityIsEnforced() {
    String c = conversation(), id = message(c, "查询 EC10001 的物流");
    var run = runs.claim(id).orElseThrow();
    var h = workbench.handoff(buyer, c, "请求人工处理");
    db.update("update account set last_seen=? where id='support'", Json.now());
    workbench.claim(support, Db.text(h, "id"));
    runs.finish(id, Db.text(run, "leaseToken"), "ORDER", "迟到回复", Map.of());
    assertEquals("CANCELLED", runs.get(buyer, id).get("status"));
    assertEquals(0, db.count("select count(*) from message where role='ASSISTANT'"));
    workbench.reply(support, c, "人工已核验");
    assertEquals(1, db.count("select count(*) from message where role='STAFF'"));
  }

  @Test
  void concurrentClaimHasOneOwner() throws Exception {
    String c = conversation();
    String h = Db.text(workbench.handoff(buyer, c, "并发接待"), "id");
    db.update("update account set last_seen=? where role<>'CUSTOMER'", Json.now());
    try (var pool = Executors.newFixedThreadPool(2)) {
      var calls =
          List.<Callable<Boolean>>of(
              () -> {
                try {
                  workbench.claim(support, h);
                  return true;
                } catch (Problem ex) {
                  return false;
                }
              },
              () -> {
                try {
                  workbench.claim(identities.byId("support2"), h);
                  return true;
                } catch (Problem ex) {
                  return false;
                }
              });
      assertEquals(
          1,
          pool.invokeAll(calls).stream()
              .filter(
                  f -> {
                    try {
                      return f.get();
                    } catch (Exception ex) {
                      throw new RuntimeException(ex);
                    }
                  })
              .count());
    }
  }

  @Test
  void draftConfirmationReviewAndDuplicateCallbackDoNotDuplicateMoney() {
    var d = draft(conversation(), "EC10001");
    String key = Json.id();
    var c = aftersales.confirm(buyer, Db.text(d, "id"), 1, key);
    assertEquals(c.get("id"), aftersales.confirm(buyer, Db.text(d, "id"), 1, key).get("id"));
    assertThrows(Problem.class, () -> aftersales.confirm(buyer2, Db.text(d, "id"), 1, Json.id()));
    assertThrows(Problem.class, () -> aftersales.review(support, Db.text(c, "id"), true, "通过"));
    aftersales.review(admin, Db.text(c, "id"), true, "核验通过");
    aftersales.review(admin, Db.text(c, "id"), true, "核验通过");
    assertEquals(1, db.count("select count(*) from action_command"));
    var command = db.one("select * from action_command");
    commands.dispatch(Db.text(command, "id"));
    commands.outcome(
        "test-callback",
        Db.text(command, "id"),
        "SUCCEEDED",
        29900,
        Db.text(command, "externalId"));
    commands.outcome(
        "test-callback",
        Db.text(command, "id"),
        "SUCCEEDED",
        29900,
        Db.text(command, "externalId"));
    commands.outcome(
        "same-result-new-event",
        Db.text(command, "id"),
        "SUCCEEDED",
        29900,
        Db.text(command, "externalId"));
    assertEquals(29900, db.count("select refunded_minor from shop_order where id='EC10001'"));
    assertEquals(0, db.count("select reserved_minor from shop_order where id='EC10001'"));
    assertThrows(
        Problem.class,
        () ->
            commands.outcome(
                "conflict",
                Db.text(command, "id"),
                "FAILED",
                29900,
                Db.text(command, "externalId")));
  }

  @Test
  void expiredAndStaleDraftsAreRejected() {
    var d = draft(conversation(), "EC10001");
    db.update("update aftersale_draft set expires_at=0 where id=?", d.get("id"));
    assertThrows(Problem.class, () -> confirm(d));
    var fresh = draft(conversation(), "EC10001");
    db.update("update shop_order set version=version+1 where id='EC10001'");
    assertThrows(Problem.class, () -> confirm(fresh));
    assertEquals(0, db.count("select count(*) from aftersale_case"));
  }

  @Test
  void oneOrderCannotReserveTwoRefunds() {
    var first = draft(conversation(), "EC10001");
    var second = draft(conversation(), "EC10001");
    confirm(first);
    assertThrows(Problem.class, () -> confirm(second));
    assertEquals(29900, db.count("select reserved_minor from shop_order where id='EC10001'"));
  }

  @Test
  void returnsRequireReceiptAndUnknownRequiresReconciliation() {
    String id = confirm(draft(conversation(), "EC10003"));
    aftersales.review(admin, id, true, "准许退货核验");
    assertEquals("WAITING_RETURN", aftersales.detail(buyer, id).get("status"));
    assertEquals(0, db.count("select count(*) from action_command"));
    aftersales.receiveReturn(admin, id);
    var cmd = db.one("select * from action_command");
    commands.dispatch(Db.text(cmd, "id"));
    commands.outcome("unknown", Db.text(cmd, "id"), "UNKNOWN", 29900, Db.text(cmd, "externalId"));
    assertEquals(0, db.count("select refunded_minor from shop_order where id='EC10003'"));
    commands.outcome(
        "reconciled", Db.text(cmd, "id"), "SUCCEEDED", 29900, Db.text(cmd, "externalId"));
    assertEquals("COMPLETED", aftersales.detail(buyer, id).get("status"));
  }

  @Test
  void knowledgeApprovalVisibilityWithdrawalAndReleaseCas() {
    var doc =
        knowledge.create(
            support, "内部售后标准", "内部赔付上限与特殊补偿审批流程", "INTERNAL", 0L, 4102444800000L, null);
    assertThrows(Problem.class, () -> knowledge.status(support, Db.text(doc, "id"), "APPROVED"));
    knowledge.status(admin, Db.text(doc, "id"), "APPROVED");
    var release = knowledge.build(admin);
    knowledge.activate(admin, Db.text(release, "id"), 1);
    assertTrue(
        knowledge.search(buyer, "特殊补偿审批", null).stream()
            .noneMatch(e -> e.documentId().equals(doc.get("id"))));
    assertTrue(
        knowledge.search(admin, "特殊补偿审批", null).stream()
            .anyMatch(e -> e.documentId().equals(doc.get("id"))));
    assertThrows(Problem.class, () -> knowledge.activate(admin, "release-initial", 1));
    knowledge.status(admin, "policy-initial", "WITHDRAWN");
    assertTrue(knowledge.search(buyer, "退款申请", null).isEmpty());
  }

  @Test
  void internalTicketNotesAreHiddenFromBuyer() {
    String c = conversation();
    String h = Db.text(workbench.handoff(buyer, c, "需要工单"), "id");
    db.update("update account set last_seen=? where id='support'", Json.now());
    workbench.claim(support, h);
    String ticket = Db.text(workbench.tickets(buyer).getFirst(), "id");
    workbench.transition(support, ticket, "NOTE", "内部核验记录", true);
    assertTrue(Json.write(workbench.ticket(support, ticket)).contains("内部核验记录"));
    assertFalse(Json.write(workbench.ticket(buyer, ticket)).contains("内部核验记录"));
  }

  @Test
  void httpLoginCsrfAndPermissionBoundaries() throws Exception {
    var client =
        HttpClient.newBuilder()
            .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
            .build();
    assertEquals(401, http(client, "GET", "/conversations", null, null).statusCode());
    var csrf = Json.map(http(client, "GET", "/auth/csrf", null, null).body());
    assertEquals(
        403,
        http(
                client,
                "POST",
                "/auth/login",
                Map.of("username", "buyer", "password", "Integration-test-only-2026!"),
                null)
            .statusCode());
    assertEquals(
        200,
        http(
                client,
                "POST",
                "/auth/login",
                Map.of("username", "buyer", "password", "Integration-test-only-2026!"),
                csrf.get("token").toString())
            .statusCode());
    assertEquals(200, http(client, "GET", "/auth/me", null, null).statusCode());
    csrf = Json.map(http(client, "GET", "/auth/csrf", null, null).body());
    assertEquals(403, http(client, "GET", "/operations/overview", null, null).statusCode());
    assertEquals(404, http(client, "GET", "/orders/OTHER001", null, null).statusCode());
    var created =
        http(
            client,
            "POST",
            "/conversations",
            Map.of("title", "HTTP 回归会话"),
            csrf.get("token").toString());
    assertEquals(200, created.statusCode(), created.body());
  }

  HttpResponse<String> http(HttpClient client, String method, String path, Object body, String csrf)
      throws Exception {
    var builder =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
            .header("Content-Type", "application/json");
    if (csrf != null) builder.header("X-CSRF-TOKEN", csrf);
    builder.method(
        method,
        body == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(Json.write(body)));
    return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
  }
}
