package cn.ecommerce.support;

import static org.junit.jupiter.api.Assertions.*;

import cn.ecommerce.support.aftersale.*;
import cn.ecommerce.support.agent.*;
import cn.ecommerce.support.conversation.ConversationService;
import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:recovery;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
      "platform.workers-enabled=false",
      "platform.sandbox-password=Recovery-only-test!"
    })
@ActiveProfiles("test")
class RecoveryConcurrencyTest {
  @Autowired Db db;
  @Autowired IdentityService identities;
  @Autowired ConversationService conversations;
  @Autowired RunService runs;
  @Autowired AftersaleService aftersales;

  @Test
  void expiredWorkerCannotOverwriteRecoveredRun() {
    Actor a = identities.byId("buyer");
    String c = Db.text(conversations.create(a, "租约恢复验证"), "id");
    String id = conversations.send(a, c, "查询订单 EC10001", Json.id()).get("runId").toString();
    var old = runs.claim(id).orElseThrow();
    db.update("update agent_run set lease_until=0 where id=?", id);
    runs.recover();
    var current = runs.claim(id).orElseThrow();
    assertNotEquals(old.get("leaseToken"), current.get("leaseToken"));
    runs.finish(id, Db.text(old, "leaseToken"), "ORDER", "旧结果", Map.of());
    assertEquals("RUNNING", runs.get(a, id).get("status"));
    runs.finish(id, Db.text(current, "leaseToken"), "ORDER", "恢复后结果", Map.of());
    assertEquals("COMPLETED", runs.get(a, id).get("status"));
    assertEquals(
        0, db.count("select count(*) from message where conversation_id=? and content='旧结果'", c));
  }

  @Test
  void cancelledRunRejectsLateIncrement() {
    Actor a = identities.byId("buyer");
    String c = Db.text(conversations.create(a, "取消增量隔离"), "id");
    String id = Db.text(conversations.send(a, c, "查询订单 EC10002", Json.id()), "runId");
    var run = runs.claim(id).orElseThrow();
    runs.delta(id, Db.text(run, "leaseToken"), "已核验的临时正文");
    runs.cancel(a, id);
    assertThrows(Problem.class, () -> runs.delta(id, Db.text(run, "leaseToken"), "迟到正文"));
    assertEquals(
        1,
        db.count(
            "select count(*) from run_event where run_id=? and event_type='answer.delta'", id));
    assertEquals("CANCELLED", runs.get(a, id).get("status"));
  }

  @Test
  void concurrentConfirmationsCreateOnlyOneCase() throws Exception {
    Actor a = identities.byId("buyer");
    String c = Db.text(conversations.create(a, "并发确认验证"), "id");
    var d = aftersales.prepare(a, c, "EC10001", "买错商品", Json.id());
    String id = Db.text(d, "id"), key = Json.id();
    try (var pool = Executors.newFixedThreadPool(4)) {
      List<Callable<String>> actions = new ArrayList<>();
      for (int i = 0; i < 4; i++)
        actions.add(() -> Db.text(aftersales.confirm(a, id, 1, key), "id"));
      Set<String> results = new HashSet<>();
      for (var future : pool.invokeAll(actions)) results.add(future.get());
      assertEquals(1, results.size());
      assertEquals(1, db.count("select count(*) from aftersale_case where draft_id=?", id));
      assertEquals(29900, db.count("select reserved_minor from shop_order where id='EC10001'"));
    }
  }
}
