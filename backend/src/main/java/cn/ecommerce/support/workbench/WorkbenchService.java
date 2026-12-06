package cn.ecommerce.support.workbench;

import cn.ecommerce.support.agent.RunService;
import cn.ecommerce.support.conversation.ConversationService;
import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WorkbenchService {
  private final Db db;
  private final IdentityService identity;
  private final ConversationService conversations;
  private final RunService runs;

  public WorkbenchService(
      Db db, IdentityService identity, ConversationService conversations, RunService runs) {
    this.db = db;
    this.identity = identity;
    this.conversations = conversations;
    this.runs = runs;
  }

  @Transactional
  public Map<String, Object> handoff(Actor a, String conversationId, String reason) {
    var c = identity.conversation(a, conversationId, true);
    if (c.get("mode").equals("CLOSED")) throw Problem.conflict("会话已结束");
    var previous =
        db.optional("select * from handoff_request where conversation_id=?", conversationId);
    if (!c.get("mode").equals("AI_ACTIVE") && previous.isPresent()) return previous.get();
    db.update(
        "update conversation set"
            + " mode='WAITING_HUMAN',mode_version=mode_version+1,assigned_to=null,updated_at=?"
            + " where id=?",
        Json.now(),
        conversationId);
    runs.cancelConversation(conversationId);
    String summary =
        "买家诉求："
            + reason
            + "\n已核验信息与历史回复请见当前会话。售后申请："
            + db.count(
                "select count(*) from aftersale_draft where conversation_id=?", conversationId)
            + " 条。";
    String handoffId = previous.map(r -> Db.text(r, "id")).orElseGet(Json::id);
    int priority = reason.contains("投诉") ? 100 : 50;
    if (previous.isPresent())
      db.update(
          "update handoff_request set reason=?,summary=?,priority=?,status='WAITING',created_at=?"
              + " where id=?",
          reason,
          summary,
          priority,
          Json.now(),
          handoffId);
    else
      db.update(
          "insert into"
              + " handoff_request(id,tenant_id,shop_id,conversation_id,reason,priority,status,summary,created_at)"
              + " values(?,?,?,?,?,?,'WAITING',?,?)",
          handoffId,
          a.tenantId(),
          a.shopId(),
          conversationId,
          reason,
          priority,
          summary,
          Json.now());
    if (db.count(
            "select count(*) from service_ticket where conversation_id=? and status<>'CLOSED'",
            conversationId)
        == 0) {
      String ticket = Json.id();
      db.update(
          "insert into"
              + " service_ticket(id,tenant_id,shop_id,conversation_id,customer_id,status,category,summary,due_at,created_at,updated_at)"
              + " values(?,?,?,?,?,'NEW','CONSULTATION',?,?,?,?)",
          ticket,
          a.tenantId(),
          a.shopId(),
          conversationId,
          c.get("customerId"),
          reason,
          Json.now() + 3_600_000,
          Json.now(),
          Json.now());
      ticketEvent(ticket, a.id(), "CREATED", reason, false);
    }
    conversations.append(
        a.tenantId(),
        conversationId,
        "system",
        "SYSTEM",
        "已进入人工接待队列。无人在线时将保留为留言工单。",
        Map.of("handoffId", handoffId));
    db.audit(a.tenantId(), a.id(), "handoff.requested", conversationId, Map.of("reason", reason));
    return db.one("select * from handoff_request where id=?", handoffId);
  }

  @Transactional
  public Map<String, Object> claim(Actor a, String id) {
    if (!a.staff()) throw new Problem(403, "forbidden", "需要员工权限");
    var staff = db.one("select * from account where id=? for update", a.id());
    var h =
        db.one(
            "select * from handoff_request where id=? and tenant_id=? and shop_id=?",
            id,
            a.tenantId(),
            a.shopId());
    var c = identity.conversation(a, Db.text(h, "conversationId"), true);
    if (!c.get("mode").equals("WAITING_HUMAN")) throw Problem.conflict("会话已被接待或已退出队列");
    if (db.count(
            "select count(*) from conversation where assigned_to=? and mode='HUMAN_ACTIVE'", a.id())
        >= Db.number(staff, "capacity")) throw Problem.conflict("当前接待数已达上限");
    if (Json.now() - Db.number(staff, "lastSeen") > 90_000) throw Problem.conflict("请先上线再接单");
    db.update(
        "update conversation set"
            + " mode='HUMAN_ACTIVE',mode_version=mode_version+1,assigned_to=?,updated_at=? where"
            + " id=?",
        a.id(),
        Json.now(),
        c.get("id"));
    db.update("update handoff_request set status='ASSIGNED' where id=?", id);
    db.update(
        "update service_ticket set assigned_to=?,status='ASSIGNED',updated_at=? where"
            + " conversation_id=? and status='NEW'",
        a.id(),
        Json.now(),
        c.get("id"));
    conversations.append(
        a.tenantId(), Db.text(c, "id"), a.id(), "SYSTEM", a.displayName() + " 已接入会话", Map.of());
    db.audit(a.tenantId(), a.id(), "handoff.claimed", Db.text(c, "id"), Map.of());
    return identity.conversation(a, Db.text(c, "id"), false);
  }

  @Transactional
  public void reply(Actor a, String conversation, String content) {
    var c = identity.conversation(a, conversation, true);
    if (!a.staff() || !a.id().equals(c.get("assignedTo")) || !c.get("mode").equals("HUMAN_ACTIVE"))
      throw new Problem(403, "not_assigned", "请先接管该会话");
    conversations.append(
        a.tenantId(),
        conversation,
        a.id(),
        "STAFF",
        content,
        Map.of("displayName", a.displayName()));
  }

  @Transactional
  public void mode(Actor a, String conversation, String target, String nextStaff) {
    if (!a.staff()) throw new Problem(403, "forbidden", "需要员工权限");
    if (target.equals("TRANSFER")) {
      if (db.count(
              "select count(*) from shop_membership where account_id=? and tenant_id=? and"
                  + " shop_id=? and role<>'CUSTOMER'",
              nextStaff,
              a.tenantId(),
              a.shopId())
          != 1) throw Problem.missing();
      var next = db.one("select * from account where id=? and enabled=true for update", nextStaff);
      if (Json.now() - Db.number(next, "lastSeen") > 90_000) throw Problem.conflict("目标坐席不在线");
      if (db.count(
              "select count(*) from conversation where assigned_to=? and mode='HUMAN_ACTIVE'",
              nextStaff)
          >= Db.number(next, "capacity")) throw Problem.conflict("目标坐席接待已满");
    }
    var c = identity.conversation(a, conversation, true);
    if (!a.id().equals(c.get("assignedTo")) || !c.get("mode").equals("HUMAN_ACTIVE"))
      throw new Problem(403, "not_assigned", "仅当前接待坐席可以操作");
    String result =
        switch (target) {
          case "AI_ACTIVE", "CLOSED" -> target;
          case "TRANSFER" -> "HUMAN_ACTIVE";
          default -> throw Problem.bad("无效接待操作");
        };
    db.update(
        "update conversation set mode=?,mode_version=mode_version+1,assigned_to=?,updated_at=?"
            + " where id=?",
        result,
        target.equals("TRANSFER") ? nextStaff : null,
        Json.now(),
        conversation);
    db.update(
        "update handoff_request set status=? where conversation_id=?",
        target.equals("TRANSFER") ? "ASSIGNED" : "CLOSED",
        conversation);
    if (target.equals("TRANSFER"))
      db.update(
          "update service_ticket set assigned_to=?,updated_at=? where conversation_id=? and status"
              + " not in ('RESOLVED','CLOSED')",
          nextStaff,
          Json.now(),
          conversation);
    conversations.append(
        a.tenantId(),
        conversation,
        a.id(),
        "SYSTEM",
        target.equals("TRANSFER")
            ? "会话已转交另一位客服"
            : target.equals("CLOSED") ? "本次人工接待已结束" : "已交还智能客服接待",
        Map.of());
    db.audit(
        a.tenantId(), a.id(), "conversation.mode_changed", conversation, Map.of("target", target));
  }

  public List<Map<String, Object>> queue(Actor a) {
    return db.list(
        "select h.*,c.title,c.customer_id from handoff_request h join conversation c on"
            + " c.id=h.conversation_id where h.tenant_id=? and h.shop_id=? and h.status='WAITING'"
            + " order by (h.priority + (? - h.created_at)/60000) desc,h.created_at",
        a.tenantId(),
        a.shopId(),
        Json.now());
  }

  public List<Map<String, Object>> tickets(Actor a) {
    return db.list(
        "select * from service_ticket where tenant_id=? and shop_id=?"
            + (a.staff() ? "" : " and customer_id=?")
            + " order by updated_at desc",
        a.staff()
            ? new Object[] {a.tenantId(), a.shopId()}
            : new Object[] {a.tenantId(), a.shopId(), a.id()});
  }

  public Map<String, Object> ticket(Actor a, String id) {
    var row =
        db.one(
            "select * from service_ticket where id=? and tenant_id=? and shop_id=?",
            id,
            a.tenantId(),
            a.shopId());
    if (!a.staff() && !a.id().equals(row.get("customerId"))) throw Problem.missing();
    row.put(
        "events",
        db.list(
            "select * from ticket_event where ticket_id=?"
                + (a.staff() ? "" : " and internal_only=false")
                + " order by created_at",
            id));
    return row;
  }

  @Transactional
  public void transition(Actor a, String id, String target, String content, boolean internal) {
    var row = ticket(a, id);
    db.one("select id from service_ticket where id=? for update", id);
    row = ticket(a, id);
    if (!a.staff()) {
      if (!target.equals("PROCESSING") || !row.get("status").equals("RESOLVED"))
        throw new Problem(403, "forbidden", "买家只能重开已解决工单");
      internal = false;
    } else if (!a.admin() && !a.id().equals(row.get("assignedTo")))
      throw new Problem(403, "not_assigned", "仅工单处理人可操作");
    Map<String, Set<String>> allowed =
        Map.of(
            "NEW",
            Set.of("ASSIGNED"),
            "ASSIGNED",
            Set.of("PROCESSING", "RESOLVED"),
            "PROCESSING",
            Set.of("WAITING_CUSTOMER", "WAITING_EXTERNAL", "RESOLVED"),
            "WAITING_CUSTOMER",
            Set.of("PROCESSING", "RESOLVED"),
            "WAITING_EXTERNAL",
            Set.of("PROCESSING", "RESOLVED"),
            "RESOLVED",
            Set.of("PROCESSING", "CLOSED"),
            "CLOSED",
            Set.of());
    if (!target.equals("NOTE")) {
      if (!allowed.getOrDefault(Db.text(row, "status"), Set.of()).contains(target))
        throw Problem.conflict("非法工单状态流转");
      db.update(
          "update service_ticket set status=?,assigned_to=?,resolution=?,updated_at=? where id=?",
          target,
          target.equals("ASSIGNED") ? a.id() : row.get("assignedTo"),
          target.equals("RESOLVED") ? content : row.get("resolution"),
          Json.now(),
          id);
    }
    ticketEvent(id, a.id(), target, content, internal);
    db.audit(a.tenantId(), a.id(), "ticket." + target, id, Map.of("internal", internal));
  }

  private void ticketEvent(String id, String actor, String type, String text, boolean internal) {
    db.update(
        "insert into"
            + " ticket_event(id,ticket_id,actor_id,event_type,content,internal_only,created_at)"
            + " values(?,?,?,?,?,?,?)",
        Json.id(),
        id,
        actor,
        type,
        text,
        internal,
        Json.now());
  }
}
