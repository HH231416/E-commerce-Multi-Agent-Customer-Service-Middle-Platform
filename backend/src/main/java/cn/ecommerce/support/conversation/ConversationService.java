package cn.ecommerce.support.conversation;

import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ConversationService {
  private final Db db;
  private final IdentityService identity;

  public ConversationService(Db db, IdentityService identity) {
    this.db = db;
    this.identity = identity;
  }

  public List<Map<String, Object>> list(Actor a) {
    return db.list(
        "select * from conversation where tenant_id=? and shop_id=?"
            + (a.staff() ? "" : " and customer_id=?")
            + " order by updated_at desc",
        a.staff()
            ? new Object[] {a.tenantId(), a.shopId()}
            : new Object[] {a.tenantId(), a.shopId(), a.id()});
  }

  @Transactional
  public Map<String, Object> create(Actor a, String title) {
    if (a.staff()) throw new Problem(403, "customer_required", "员工请从工作台接待买家会话");
    String id = Json.id();
    long now = Json.now();
    db.update(
        "insert into conversation(id,tenant_id,shop_id,customer_id,title,created_at,updated_at)"
            + " values(?,?,?,?,?,?,?)",
        id,
        a.tenantId(),
        a.shopId(),
        a.id(),
        title,
        now,
        now);
    return identity.conversation(a, id, false);
  }

  public Map<String, Object> detail(Actor a, String id) {
    Map<String, Object> result = new LinkedHashMap<>(identity.conversation(a, id, false));
    var messages =
        db.list("select * from message where conversation_id=? order by created_at,id", id);
    for (var row : messages) {
      row.put("metadata", Json.map(row.remove("metadata")));
      row.remove("clientKey");
    }
    result.put("messages", messages);
    result.put(
        "drafts",
        db.list(
            "select * from aftersale_draft where conversation_id=? and tenant_id=? and"
                + " status='AWAITING_CONFIRMATION' and expires_at>?",
            id,
            a.tenantId(),
            Json.now()));
    result.put(
        "runs",
        db.list(
            "select id,status,intent,error_code,created_at from agent_run where conversation_id=?"
                + " order by created_at desc",
            id));
    result.put(
        "attachments",
        db.list(
            "select id,original_name,media_type,size_bytes,created_at from conversation_attachment"
                + " where conversation_id=? order by created_at",
            id));
    return result;
  }

  @Transactional
  public Map<String, Object> send(
      Actor a, String conversationId, String content, String clientKey) {
    if (a.staff()) throw new Problem(403, "customer_required", "员工回复请使用工作台接口");
    var c = identity.conversation(a, conversationId, true);
    var previous =
        db.optional(
            "select * from message where conversation_id=? and client_key=?",
            conversationId,
            clientKey);
    if (previous.isPresent()) {
      if (!content.equals(previous.get().get("content"))) throw Problem.conflict("同一消息键不能用于不同内容");
      return accepted(Db.text(previous.get(), "id"));
    }
    if (c.get("mode").equals("CLOSED")) throw Problem.conflict("该会话已结束，请新建会话");
    String messageId = Json.id();
    long now = Json.now();
    db.update(
        "insert into"
            + " message(id,tenant_id,conversation_id,actor_id,role,content,metadata,client_key,created_at)"
            + " values(?,?,?,?,'USER',?,'{}',?,?)",
        messageId,
        a.tenantId(),
        conversationId,
        a.id(),
        content,
        clientKey,
        now);
    db.update("update conversation set updated_at=? where id=?", now, conversationId);
    if (c.get("mode").equals("AI_ACTIVE")) {
      String runId = Json.id();
      db.update(
          "insert into"
              + " agent_run(id,tenant_id,conversation_id,message_id,customer_id,mode_version,status,payload,created_at,updated_at)"
              + " values(?,?,?,?,?,?,'QUEUED',?,?,?)",
          runId,
          a.tenantId(),
          conversationId,
          messageId,
          a.id(),
          c.get("modeVersion"),
          Json.write(Map.of("content", content)),
          now,
          now);
      db.update(
          "insert into run_event(id,run_id,sequence_no,event_type,payload,created_at)"
              + " values(?,?,1,'message.accepted',?,?)",
          Json.id(),
          runId,
          Json.write(Map.of("messageId", messageId)),
          now);
    }
    return accepted(messageId);
  }

  private Map<String, Object> accepted(String messageId) {
    var run = db.optional("select id,status from agent_run where message_id=?", messageId);
    return Map.of(
        "messageId",
        messageId,
        "runId",
        run.map(r -> r.get("id")).orElse(""),
        "status",
        run.map(r -> r.get("status")).orElse("DELIVERED"));
  }

  public void append(
      String tenant,
      String conversation,
      String actor,
      String role,
      String content,
      Object metadata) {
    db.update(
        "insert into"
            + " message(id,tenant_id,conversation_id,actor_id,role,content,metadata,created_at)"
            + " values(?,?,?,?,?,?,?,?)",
        Json.id(),
        tenant,
        conversation,
        actor,
        role,
        content,
        Json.write(metadata),
        Json.now());
    db.update("update conversation set updated_at=? where id=?", Json.now(), conversation);
  }
}
