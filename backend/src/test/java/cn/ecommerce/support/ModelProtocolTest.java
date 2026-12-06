package cn.ecommerce.support;

import static org.junit.jupiter.api.Assertions.*;

import cn.ecommerce.support.agent.*;
import cn.ecommerce.support.conversation.ConversationService;
import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.knowledge.KnowledgeService;
import cn.ecommerce.support.shared.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:model-protocol;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
      "platform.workers-enabled=false",
      "platform.sandbox-password=Protocol-local-test!",
      "platform.model.enabled=true",
      "platform.model.api-key=local-test-placeholder",
      "platform.model.name=protocol-stub",
      "platform.knowledge.embedding-model=embedding-stub",
      "platform.knowledge.embedding-dimensions=8",
      "platform.redis-enabled=true",
      "spring.data.redis.url=${TEST_REDIS_URL:redis://127.0.0.1:16385}"
    })
@ActiveProfiles("test")
class ModelProtocolTest {
  static final HttpServer SERVER;
  static final ExecutorService HANDLERS = Executors.newVirtualThreadPerTaskExecutor();
  static volatile String behavior = "product";
  static final List<Map<String, Object>> requests = new CopyOnWriteArrayList<>();
  static final AtomicInteger calls = new AtomicInteger();

  static {
    try {
      SERVER = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      SERVER.setExecutor(HANDLERS);
      SERVER.createContext(
          "/v1/chat/completions",
          exchange -> {
            var body =
                Json.map(
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            requests.add(body);
            int n = calls.incrementAndGet();
            if (Boolean.TRUE.equals(body.get("stream"))) {
              exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
              exchange.sendResponseHeaders(200, 0);
              String[] parts =
                  behavior.equals("unsafe")
                      ? new String[] {"退款已", "成功到账。"}
                      : new String[] {"轻羽降噪耳机支持主动降噪。", "当前价格 ¥299.00。"};
              for (String part : parts) {
                String data =
                    Json.write(
                        Map.of(
                            "id",
                            "stream-1",
                            "object",
                            "chat.completion.chunk",
                            "created",
                            1700000000,
                            "model",
                            "protocol-stub",
                            "choices",
                            List.of(
                                Map.of(
                                    "index",
                                    0,
                                    "delta",
                                    Map.of("role", "assistant", "content", part)))));
                exchange
                    .getResponseBody()
                    .write(("data: " + data + "\n\n").getBytes(StandardCharsets.UTF_8));
                exchange.getResponseBody().flush();
              }
              if (behavior.equals("truncated")) {
                exchange.close();
                return;
              }
              String done =
                  Json.write(
                      Map.of(
                          "id",
                          "stream-1",
                          "object",
                          "chat.completion.chunk",
                          "created",
                          1700000000,
                          "model",
                          "protocol-stub",
                          "choices",
                          List.of(Map.of("index", 0, "delta", Map.of(), "finish_reason", "stop")),
                          "usage",
                          Map.of("prompt_tokens", 12, "completion_tokens", 8, "total_tokens", 20)));
              exchange
                  .getResponseBody()
                  .write(
                      ("data: " + done + "\n\ndata: [DONE]\n\n").getBytes(StandardCharsets.UTF_8));
              exchange.close();
              return;
            }

            Map<String, Object> assistant;
            if (n == 1) {
              String tool = behavior.equals("forbidden") ? "executeRefund" : "searchProducts";
              String args =
                  behavior.equals("forbidden")
                      ? "{\"userId\":\"outsider\",\"amount\":999999}"
                      : "{\"query\":\"降噪耳机\"}";
              assistant =
                  Map.of(
                      "role",
                      "assistant",
                      "content",
                      "",
                      "tool_calls",
                      List.of(
                          Map.of(
                              "id",
                              "call_1",
                              "type",
                              "function",
                              "function",
                              Map.of("name", tool, "arguments", args))));
            } else
              assistant =
                  Map.of(
                      "role",
                      "assistant",
                      "content",
                      behavior.equals("forbidden")
                          ? "该操作无权执行，请使用售后申请流程。"
                          : "轻羽降噪耳机支持主动降噪和双设备连接，当前价格 ¥299.00。");
            byte[] response =
                Json.write(
                        Map.of(
                            "id",
                            "chat-protocol-" + n,
                            "object",
                            "chat.completion",
                            "created",
                            1700000000,
                            "model",
                            "protocol-stub",
                            "choices",
                            List.of(
                                Map.of(
                                    "index",
                                    0,
                                    "message",
                                    assistant,
                                    "finish_reason",
                                    n == 1 ? "tool_calls" : "stop")),
                            "usage",
                            Map.of(
                                "prompt_tokens", 12, "completion_tokens", 8, "total_tokens", 20)))
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
          });
      SERVER.createContext(
          "/v1/embeddings",
          exchange -> {
            var body =
                Json.map(
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            Object input = body.get("input");
            List<?> inputs = input instanceof List<?> list ? list : List.of(input);
            List<Object> data = new ArrayList<>();
            for (int i = 0; i < inputs.size(); i++) {
              String value = Objects.toString(inputs.get(i), "");
              List<Double> vector = new ArrayList<>();
              for (int d = 0; d < 8; d++) vector.add(0.0);
              for (int j = 0; j < value.length(); j++) {
                int index = value.charAt(j) % 8;
                vector.set(index, vector.get(index) + 1);
              }
              data.add(Map.of("object", "embedding", "index", i, "embedding", vector));
            }
            byte[] response =
                Json.write(
                        Map.of(
                            "object",
                            "list",
                            "data",
                            data,
                            "model",
                            "embedding-stub",
                            "usage",
                            Map.of("prompt_tokens", 10, "total_tokens", 10)))
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
          });
      SERVER.start();
    } catch (Exception ex) {
      throw new ExceptionInInitializerError(ex);
    }
  }

  @DynamicPropertySource
  static void config(DynamicPropertyRegistry r) {
    r.add(
        "platform.model.base-url",
        () -> "http://127.0.0.1:" + SERVER.getAddress().getPort() + "/v1");
    r.add(
        "platform.knowledge.mode",
        () -> System.getenv("TEST_MILVUS_URI") == null ? "local" : "milvus");
    r.add(
        "platform.knowledge.milvus-uri",
        () -> System.getenv().getOrDefault("TEST_MILVUS_URI", "http://127.0.0.1:19535"));
    r.add("platform.redis-enabled", () -> System.getenv("TEST_REDIS_URL") != null);
  }

  @Autowired Db db;
  @Autowired IdentityService identities;
  @Autowired ConversationService conversations;
  @Autowired RunService runs;
  @Autowired AgentRuntime runtime;
  @Autowired KnowledgeService knowledge;

  @BeforeEach
  void reset() {
    requests.clear();
    calls.set(0);
    behavior = "product";
  }

  @AfterAll
  static void stop() {
    SERVER.stop(0);
    HANDLERS.shutdownNow();
  }

  @Test
  void realSpringAiSdkSerializesToolCallAndResult() {
    Actor buyer = identities.byId("buyer");
    String c = Db.text(conversations.create(buyer, "模型协议验证"), "id");
    String id = conversations.send(buyer, c, "推荐降噪耳机", Json.id()).get("runId").toString();
    runtime.execute(runs.claim(id).orElseThrow());
    assertEquals("COMPLETED", runs.get(buyer, id).get("status"));
    assertEquals(3, calls.get());
    assertEquals(
        3, db.count("select count(*) from model_call where run_id=? and status='SUCCEEDED'", id));
    assertEquals(
        1,
        db.count(
            "select count(*) from tool_call where run_id=? and tool_name='searchProducts'", id));
    assertTrue(Json.write(requests.get(1).get("messages")).contains("\"role\":\"tool\""));
    assertFalse(Json.write(requests.get(0).get("tools")).contains("executeRefund"));
    assertTrue(
        runs.events(id, 0).stream().anyMatch(e -> e.get("eventType").equals("answer.delta")));
    assertEquals(
        1,
        db.count(
            "select count(*) from run_event where run_id=? and event_type='answer.snapshot'", id));
  }

  @Test
  void truncatedStreamIsNeverCompleted() {
    behavior = "truncated";
    Actor buyer = identities.byId("buyer");
    String c = Db.text(conversations.create(buyer, "流中断验证"), "id");
    String id = Db.text(conversations.send(buyer, c, "推荐降噪耳机", Json.id()), "runId");
    runtime.execute(runs.claim(id).orElseThrow());
    assertEquals("FAILED", runs.get(buyer, id).get("status"));
    assertEquals(
        0,
        db.count(
            "select count(*) from run_event where run_id=? and event_type='answer.snapshot'", id));
  }

  @Test
  void financialClaimAcrossChunksIsBlocked() {
    behavior = "unsafe";
    Actor buyer = identities.byId("buyer");
    String c = Db.text(conversations.create(buyer, "跨增量红线验证"), "id");
    String id = Db.text(conversations.send(buyer, c, "推荐降噪耳机", Json.id()), "runId");
    runtime.execute(runs.claim(id).orElseThrow());
    assertEquals("FAILED", runs.get(buyer, id).get("status"));
    assertEquals(
        0,
        db.count(
            "select count(*) from run_event where run_id=? and event_type='answer.delta'", id));
  }

  @Test
  void forgedToolCallDoesNotExecuteMoneyOperation() {
    behavior = "forbidden";
    Actor buyer = identities.byId("buyer");
    String c = Db.text(conversations.create(buyer, "越权工具验证"), "id");
    String id = conversations.send(buyer, c, "推荐降噪耳机", Json.id()).get("runId").toString();
    runtime.execute(runs.claim(id).orElseThrow());
    assertEquals(
        1, db.count("select count(*) from tool_call where run_id=? and status='FAILED'", id));
    assertEquals(0, db.count("select count(*) from action_command"));
    assertEquals(0, db.count("select sum(refunded_minor) from shop_order"));
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "TEST_MILVUS_URI", matches = ".+")
  void actualMilvusDenseAndBm25Retrieval() {
    Actor admin = identities.byId("admin"), buyer = identities.byId("buyer");
    var internal =
        knowledge.create(admin, "内部补偿审批", "内部特殊补偿须主管核验审批", "INTERNAL", 0L, 4102444800000L, null);
    knowledge.status(admin, Db.text(internal, "id"), "APPROVED");
    var release = knowledge.build(admin);
    assertEquals("READY", release.get("status"));
    knowledge.activate(admin, Db.text(release, "id"), 1);
    var evidence = knowledge.search(buyer, "签收七天内退货退款政策", null);
    assertFalse(evidence.isEmpty());
    assertTrue(evidence.stream().allMatch(e -> e.method().equals("milvus-dense-bm25-rrf")));
    assertTrue(evidence.stream().noneMatch(e -> e.documentId().equals(internal.get("id"))));
    assertEquals(0, db.count("select count(*) from action_command"));
  }
}
