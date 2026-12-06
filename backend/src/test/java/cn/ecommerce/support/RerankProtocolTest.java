package cn.ecommerce.support;

import static org.junit.jupiter.api.Assertions.*;

import cn.ecommerce.support.agent.RuntimeGate;
import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.knowledge.*;
import cn.ecommerce.support.shared.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:rerank-protocol;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
      "platform.workers-enabled=false",
      "platform.sandbox-password=Rerank-test-only!"
    })
@ActiveProfiles("test")
class RerankProtocolTest {
  @Autowired Db db;
  @Autowired RuntimeGate gate;
  @Autowired IdentityService identity;
  HttpServer server;
  String response;
  Map<String, Object> request;

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/rerank",
        e -> {
          request = Json.map(new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
          e.sendResponseHeaders(200, bytes.length);
          e.getResponseBody().write(bytes);
          e.close();
        });
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  RerankService service(String format, boolean failOpen) {
    return new RerankService(
        db,
        gate,
        true,
        "http://127.0.0.1:" + server.getAddress().getPort() + "/rerank",
        "local-placeholder",
        "rerank-stub",
        0.5,
        failOpen,
        format);
  }

  List<KnowledgeService.Evidence> candidates() {
    return List.of(
        new KnowledgeService.Evidence("c1", "d1", "政策一", "正文一", "r1", 0.1, "rrf"),
        new KnowledgeService.Evidence("c2", "d2", "政策二", "正文二", "r1", 0.2, "rrf"));
  }

  @Test
  void standardSortsAndThresholds() {
    response =
        "{\"results\":[{\"index\":0,\"relevance_score\":0.3},{\"index\":1,\"relevance_score\":0.9}]}";
    var ranked = service("standard", true).rank(identity.byId("buyer"), "退款规则", candidates());
    assertEquals(List.of("c2"), ranked.stream().map(KnowledgeService.Evidence::id).toList());
    assertEquals("退款规则", request.get("query"));
    assertEquals("rrf+rerank", ranked.getFirst().method());
  }

  @Test
  void dashscopeUsesNestedInput() {
    response = "{\"output\":{\"results\":[{\"index\":1,\"relevance_score\":0.9}]}}";
    assertEquals(
        "c2",
        service("dashscope", false)
            .rank(identity.byId("buyer"), "退款规则", candidates())
            .getFirst()
            .id());
    assertTrue(request.get("input") instanceof Map);
    assertFalse(request.containsKey("query"));
  }

  @Test
  void badIndexIsAuditedAndDegradesExplicitly() {
    response = "{\"results\":[{\"index\":99,\"relevance_score\":0.9}]}";
    assertTrue(
        service("standard", true)
            .rank(identity.byId("buyer"), "问题", candidates())
            .getFirst()
            .method()
            .endsWith("rerank-degraded"));
    assertTrue(
        db.count(
                "select count(*) from model_call where purpose='knowledge.rerank' and"
                    + " status='FAILED'")
            > 0);
    assertThrows(
        Problem.class,
        () -> service("standard", false).rank(identity.byId("buyer"), "问题", candidates()));
  }
}
