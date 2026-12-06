package cn.ecommerce.support.operations;

import cn.ecommerce.support.agent.ModelGateway;
import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.knowledge.KnowledgeService;
import cn.ecommerce.support.shared.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class OperationsController {
  private final Db db;
  private final IdentityService identity;
  private final ModelGateway model;
  private final KnowledgeService knowledge;
  private final Environment environment;
  private final cn.ecommerce.support.integration.CommerceConnector commerce;

  public OperationsController(
      Db db,
      IdentityService identity,
      ModelGateway model,
      KnowledgeService knowledge,
      Environment environment,
      cn.ecommerce.support.integration.CommerceConnector commerce) {
    this.db = db;
    this.identity = identity;
    this.model = model;
    this.knowledge = knowledge;
    this.environment = environment;
    this.commerce = commerce;
  }

  @GetMapping("/health")
  Object health() {
    return Map.of(
        "status",
        "UP",
        "version",
        "2.0.0",
        "sandbox",
        !commerce.remote() && environment.matchesProfiles("sandbox", "test"),
        "modelEnabled",
        model.enabled(),
        "knowledgeMode",
        knowledge.mode(),
        "commerceMode",
        commerce.remote()
            ? "HTTP"
            : environment.matchesProfiles("sandbox", "test") ? "SANDBOX" : "LOCAL");
  }

  @GetMapping("/operations/overview")
  Object overview() {
    Actor a = identity.staff();
    String tenant = a.tenantId(), shop = a.shopId();
    Map<String, Object> out = new LinkedHashMap<>();
    for (var item :
        Map.of(
                "conversations",
                "conversation",
                "tickets",
                "service_ticket",
                "aftersales",
                "aftersale_case",
                "runs",
                "agent_run")
            .entrySet()) {
      String sql =
          item.getValue().equals("agent_run")
              ? "select count(*) from agent_run r join conversation c on c.id=r.conversation_id"
                  + " where r.tenant_id=? and c.shop_id=?"
              : "select count(*) from " + item.getValue() + " where tenant_id=? and shop_id=?";
      out.put(item.getKey(), db.count(sql, tenant, shop));
    }
    out.put(
        "waiting",
        db.count(
            "select count(*) from handoff_request where tenant_id=? and shop_id=? and"
                + " status='WAITING'",
            tenant,
            shop));
    out.put(
        "overdue",
        db.count(
            "select count(*) from service_ticket where tenant_id=? and shop_id=? and status not in"
                + " ('RESOLVED','CLOSED') and due_at<?",
            tenant,
            shop,
            Json.now()));
    out.put(
        "unknownCommands",
        db.count(
            "select count(*) from action_command where tenant_id=? and shop_id=? and"
                + " status='UNKNOWN'",
            tenant,
            shop));
    out.put(
        "runStates",
        db.list(
            "select r.status,count(*) as total from agent_run r join conversation c on"
                + " c.id=r.conversation_id where r.tenant_id=? and c.shop_id=? group by r.status",
            tenant,
            shop));
    out.put(
        "modelUsage",
        db.one(
            "select count(*) as calls,coalesce(sum(input_tokens),0) as"
                + " known_input_tokens,coalesce(sum(output_tokens),0) as"
                + " known_output_tokens,sum(case when input_tokens is null then 1 else 0 end) as"
                + " unknown_usage_calls from model_call where tenant_id=? and shop_id=?",
            tenant,
            shop));
    out.put(
        "connectors",
        Map.of(
            "commerce",
            commerce.remote()
                ? "HTTP"
                : environment.matchesProfiles("sandbox", "test") ? "SANDBOX" : "LOCAL",
            "model",
            model.enabled() ? "ENABLED" : "DISABLED",
            "knowledge",
            knowledge.mode()));
    return out;
  }

  @GetMapping("/agentops/runs")
  Object runs() {
    Actor a = identity.staff();
    return db.list(
        "select"
            + " r.id,r.conversation_id,r.status,r.intent,r.error_code,r.model_calls,r.prompt_version,r.knowledge_release,r.created_at,r.updated_at"
            + " from agent_run r join conversation c on c.id=r.conversation_id where r.tenant_id=?"
            + " and c.shop_id=? order by r.created_at desc limit 200",
        a.tenantId(),
        a.shopId());
  }

  @GetMapping("/agentops/runs/{id}")
  Object run(@PathVariable String id) {
    Actor a = identity.staff();
    var r = db.one("select * from agent_run where id=? and tenant_id=?", id, a.tenantId());
    identity.conversation(a, Db.text(r, "conversationId"), false);
    r.remove("payload");
    r.remove("leaseToken");
    r.put(
        "events",
        db.list(
            "select sequence_no,event_type,payload,created_at from run_event where run_id=? order"
                + " by sequence_no",
            id));
    r.put(
        "tools",
        db.list(
            "select tool_name,status,created_at from tool_call where run_id=? order by created_at",
            id));
    r.put(
        "models",
        db.list(
            "select purpose,model_name,status,input_tokens,output_tokens,duration_ms,created_at"
                + " from model_call where run_id=? order by created_at",
            id));
    r.put(
        "checkpoint",
        db.optional("select node,updated_at from run_checkpoint where run_id=?", id)
            .orElse(Map.of()));
    return r;
  }

  @GetMapping("/operations/audit")
  Object audit() {
    Actor a = identity.admin();
    return db.list(
        "select * from audit_event where tenant_id=? order by created_at desc limit 100",
        a.tenantId());
  }

  public record StaffUpdate(@Min(1) @Max(20) int capacity, boolean enabled) {}

  @PostMapping("/operations/staff/{id}")
  @Transactional
  Object staff(@PathVariable String id, @Valid @RequestBody StaffUpdate body) {
    Actor a = identity.admin();
    var s =
        db.one(
            "select * from account where id=? and tenant_id=? and shop_id=? and role<>'CUSTOMER'"
                + " for update",
            id,
            a.tenantId(),
            a.shopId());
    if (id.equals(a.id()) && !body.enabled()) throw Problem.bad("不能停用当前登录管理员");
    if (!body.enabled()
        && db.count(
                "select count(*) from conversation where assigned_to=? and mode='HUMAN_ACTIVE'", id)
            > 0) throw Problem.conflict("该坐席仍有接待任务，请先转派");
    if (body.capacity()
        < db.count(
            "select count(*) from conversation where assigned_to=? and mode='HUMAN_ACTIVE'", id))
      throw Problem.conflict("容量不能低于当前接待数");
    db.update(
        "update account set capacity=?,enabled=? where id=?",
        body.capacity(),
        body.enabled(),
        s.get("id"));
    db.audit(
        a.tenantId(),
        a.id(),
        "staff.updated",
        id,
        Map.of("capacity", body.capacity(), "enabled", body.enabled()));
    return Map.of("ok", true);
  }
}
