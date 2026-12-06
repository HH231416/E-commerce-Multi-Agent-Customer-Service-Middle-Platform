package cn.ecommerce.support.agent;

import cn.ecommerce.support.conversation.ConversationService;
import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RunService {
  private final Db db;
  private final IdentityService identity;
  private final ConversationService conversations;

  public RunService(Db db, IdentityService identity, ConversationService conversations) {
    this.db = db;
    this.identity = identity;
    this.conversations = conversations;
  }

  public Map<String, Object> get(Actor actor, String id) {
    var run = db.one("select * from agent_run where id=? and tenant_id=?", id, actor.tenantId());
    identity.conversation(actor, Db.text(run, "conversationId"), false);
    return run;
  }

  @Transactional
  public Optional<Map<String, Object>> claim(String id) {
    var initial = db.one("select * from agent_run where id=?", id);
    var c =
        db.one("select * from conversation where id=? for update", initial.get("conversationId"));
    var run = db.one("select * from agent_run where id=? for update", id);
    if (!run.get("status").equals("QUEUED")) return Optional.empty();
    if (!c.get("mode").equals("AI_ACTIVE")
        || !c.get("modeVersion").equals(run.get("modeVersion"))) {
      cancelLocked(run, "接待模式已变化");
      return Optional.empty();
    }
    if (db.count(
            "select count(*) from agent_run where conversation_id=? and status='RUNNING'",
            c.get("id"))
        > 0) return Optional.empty();
    var first =
        db.one(
            "select id from agent_run where conversation_id=? and status='QUEUED' order by"
                + " created_at,id limit 1",
            c.get("id"));
    if (!id.equals(first.get("id"))) return Optional.empty();
    String lease = Json.id();
    long now = Json.now();
    db.update(
        "update agent_run set"
            + " status='RUNNING',lease_token=?,lease_until=?,attempts=attempts+1,updated_at=? where"
            + " id=?",
        lease,
        now + 35_000,
        now,
        id);
    eventLocked(id, "run.started", Map.of("status", "RUNNING"));
    return Optional.of(db.one("select * from agent_run where id=?", id));
  }

  @Transactional
  public boolean alive(String id, String lease) {
    return db.count(
            "select count(*) from agent_run r join conversation c on c.id=r.conversation_id where"
                + " r.id=? and r.status='RUNNING' and r.lease_token=? and r.lease_until>? and"
                + " c.mode='AI_ACTIVE' and c.mode_version=r.mode_version",
            id,
            lease,
            Json.now())
        == 1;
  }

  @Transactional
  public void progress(String id, String lease, String status) {
    if (alive(id, lease)) {
      db.one("select id from agent_run where id=? for update", id);
      eventLocked(id, "run.progress", Map.of("status", status));
    }
  }

  @Transactional
  public void checkpoint(String id, String lease, String node, Object data) {
    db.one("select id from agent_run where id=? for update", id);
    if (!alive(id, lease)) throw Problem.conflict("运行已过期或已取消");
    if (db.count("select count(*) from run_checkpoint where run_id=?", id) > 0)
      db.update(
          "update run_checkpoint set lease_token=?,node=?,payload=?,updated_at=? where run_id=?",
          lease,
          node,
          Json.write(data),
          Json.now(),
          id);
    else
      db.update(
          "insert into run_checkpoint(run_id,lease_token,node,payload,updated_at)"
              + " values(?,?,?,?,?)",
          id,
          lease,
          node,
          Json.write(data),
          Json.now());
  }

  @Transactional
  public void delta(String id, String lease, String text) {
    var initial = db.one("select conversation_id from agent_run where id=?", id);
    db.one("select id from conversation where id=? for update", initial.get("conversationId"));
    db.one("select id from agent_run where id=? for update", id);
    if (!alive(id, lease)) throw Problem.conflict("运行已取消、过期或转人工");
    if (!text.isEmpty())
      eventLocked(id, "answer.delta", Map.of("content", text, "provisional", true));
  }

  @Transactional
  public void finish(String id, String lease, String intent, String answer, Object metadata) {
    var base = db.one("select * from agent_run where id=?", id);
    db.one("select id from conversation where id=? for update", base.get("conversationId"));
    var run = db.one("select * from agent_run where id=? for update", id);
    if (!alive(id, lease)) return;
    Map<String, Object> publicMetadata = new LinkedHashMap<>(Json.map(Json.write(metadata)));
    publicMetadata.put("runId", id);
    conversations.append(
        Db.text(run, "tenantId"),
        Db.text(run, "conversationId"),
        "assistant",
        "ASSISTANT",
        answer,
        publicMetadata);
    db.update(
        "update agent_run set status='COMPLETED',intent=?,result=?,updated_at=? where id=?",
        intent,
        Json.write(Map.of("answer", answer, "metadata", publicMetadata)),
        Json.now(),
        id);
    eventLocked(id, "answer.snapshot", Map.of("content", answer));
    eventLocked(id, "run.completed", Map.of("status", "COMPLETED"));
  }

  @Transactional
  public void fail(String id, String lease, String code, String detail) {
    var run = db.one("select * from agent_run where id=? for update", id);
    if (!alive(id, lease)) return;
    db.update(
        "update agent_run set status='FAILED',error_code=?,updated_at=? where id=?",
        code,
        Json.now(),
        id);
    eventLocked(id, "run.failed", Map.of("code", code, "detail", detail));
  }

  @Transactional
  public void cancel(Actor a, String id) {
    var run = get(a, id);
    db.one("select id from conversation where id=? for update", run.get("conversationId"));
    run = db.one("select * from agent_run where id=? for update", id);
    if (Set.of("QUEUED", "RUNNING").contains(run.get("status"))) cancelLocked(run, "用户停止生成");
  }

  public void cancelConversation(String conversation) {
    for (var run :
        db.list(
            "select * from agent_run where conversation_id=? and status in ('QUEUED','RUNNING') for"
                + " update",
            conversation)) cancelLocked(run, "已转入人工服务");
  }

  private void cancelLocked(Map<String, Object> run, String detail) {
    db.update(
        "update agent_run set status='CANCELLED',updated_at=? where id=?",
        Json.now(),
        run.get("id"));
    eventLocked(Db.text(run, "id"), "run.cancelled", Map.of("detail", detail));
  }

  @Transactional
  public void recover() {
    for (var run :
        db.list(
            "select * from agent_run where status='RUNNING' and lease_until<? for update",
            Json.now())) {
      if (Db.number(run, "attempts") >= 3) {
        db.update(
            "update agent_run set status='FAILED',error_code='worker_expired',updated_at=? where"
                + " id=?",
            Json.now(),
            run.get("id"));
        eventLocked(Db.text(run, "id"), "run.failed", Map.of("detail", "任务多次恢复失败，请重试或转人工"));
      } else
        db.update(
            "update agent_run set status='QUEUED',lease_token=null,lease_until=0,updated_at=? where"
                + " id=?",
            Json.now(),
            run.get("id"));
    }
  }

  public List<Map<String, Object>> events(String id, int after) {
    var result =
        db.list(
            "select sequence_no,event_type,payload,created_at from run_event where run_id=? and"
                + " sequence_no>? order by sequence_no limit 200",
            id,
            after);
    for (var r : result) r.put("payload", Json.map(r.get("payload")));
    return result;
  }

  private void eventLocked(String id, String type, Object payload) {
    long sequence =
        db.count("select coalesce(max(sequence_no),0)+1 from run_event where run_id=?", id);
    db.update(
        "insert into run_event(id,run_id,sequence_no,event_type,payload,created_at)"
            + " values(?,?,?,?,?,?)",
        Json.id(),
        id,
        sequence,
        type,
        Json.write(payload),
        Json.now());
  }
}
