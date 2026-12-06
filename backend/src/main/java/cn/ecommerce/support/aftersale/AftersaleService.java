package cn.ecommerce.support.aftersale;

import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AftersaleService {
  public static final String RULE_VERSION = "2026-12-v1";
  private final Db db;
  private final IdentityService identity;
  private final ItemAftersaleService itemService;

  public AftersaleService(Db db, IdentityService identity, ItemAftersaleService itemService) {
    this.db = db;
    this.itemService = itemService;
    this.identity = identity;
  }

  public Map<String, Object> eligibility(Actor a, String orderId) {
    var order = identity.order(a, orderId, false);
    String operation = operation(order);
    boolean active =
        db.count(
                "select count(*) from aftersale_case where order_id=? and status not in"
                    + " ('REJECTED','COMPLETED','FAILED')",
                orderId)
            > 0;
    boolean itemServiced =
        db.count(
                "select count(*) from order_item where order_id=? and (serviced_quantity>0 or"
                    + " reserved_quantity>0)",
                orderId)
            > 0;
    long remaining =
        Db.number(order, "paidMinor")
            - Db.number(order, "refundedMinor")
            - Db.number(order, "reservedMinor");
    return Map.of(
        "orderId",
        orderId,
        "eligible",
        !operation.equals("UNSUPPORTED") && !active && !itemServiced && remaining > 0,
        "operation",
        operation,
        "amountMinor",
        remaining,
        "currency",
        order.get("currency"),
        "ruleVersion",
        RULE_VERSION,
        "requiresReview",
        true,
        "detail",
        operation.equals("UNSUPPORTED")
            ? "当前状态不适用自助整单售后，请联系人工核验"
            : active
                ? "已有处理中申请"
                : itemServiced ? "订单已进行订单项售后，请继续按订单项申请；特殊情况联系人工核验" : "可准备申请，提交前仍需重新核验");
  }

  private String operation(Map<String, Object> order) {
    if (order.get("status").equals("PAID")) return "CANCEL";
    if (order.get("status").equals("DELIVERED")
        && order.get("signedAt") != null
        && Json.now() - Db.number(order, "signedAt") <= 7 * 86400000L) return "RETURN_REFUND";
    return "UNSUPPORTED";
  }

  @Transactional
  public Map<String, Object> prepare(
      Actor a, String conversation, String orderId, String reason, String key) {
    if (a.staff()) throw new Problem(403, "customer_required", "草案由买家本人准备");
    if (conversation != null && !conversation.isBlank())
      identity.conversation(a, conversation, true);
    var order = identity.order(a, orderId, true);
    var previous =
        db.optional(
            "select * from aftersale_draft where tenant_id=? and customer_id=? and request_key=?",
            a.tenantId(),
            a.id(),
            key);
    if (previous.isPresent()) {
      var p = previous.get();
      if (!orderId.equals(p.get("orderId"))
          || !ItemAftersaleService.items(p).isEmpty()
          || !reason.equals(p.get("reason"))
          || !Objects.equals(blankNull(conversation), p.get("conversationId")))
        throw Problem.conflict("同一申请键不能用于不同内容");
      return p;
    }
    var check = eligibility(a, orderId);
    if (!Boolean.TRUE.equals(check.get("eligible")))
      throw Problem.conflict(check.get("detail").toString());
    // 首版只接受整单剩余金额，买家和模型均不能传入金额。
    String id = Json.id();
    long now = Json.now();
    db.update(
        "insert into"
            + " aftersale_draft(id,tenant_id,shop_id,customer_id,conversation_id,order_id,operation,reason,amount_minor,currency,order_version,policy_version,status,request_key,expires_at,created_at)"
            + " values(?,?,?,?,?,?,?,?,?,?,?,?,'AWAITING_CONFIRMATION',?,?,?)",
        id,
        a.tenantId(),
        a.shopId(),
        a.id(),
        blankNull(conversation),
        orderId,
        check.get("operation"),
        reason,
        check.get("amountMinor"),
        order.get("currency"),
        order.get("version"),
        RULE_VERSION,
        key,
        now + 900_000,
        now);
    db.audit(
        a.tenantId(),
        a.id(),
        "aftersale.draft_created",
        id,
        Map.of("orderId", orderId, "ruleVersion", RULE_VERSION));
    return db.one("select * from aftersale_draft where id=?", id);
  }

  @Transactional
  public Map<String, Object> prepareFromRun(
      Actor a, Map<String, Object> run, String orderId, String reason) {
    var c = identity.conversation(a, Db.text(run, "conversationId"), true);
    var current = db.one("select * from agent_run where id=? for update", run.get("id"));
    if (!current.get("status").equals("RUNNING")
        || !Objects.equals(current.get("leaseToken"), run.get("leaseToken"))
        || Db.number(current, "leaseUntil") < Json.now()
        || !c.get("mode").equals("AI_ACTIVE")
        || !c.get("modeVersion").equals(run.get("modeVersion")))
      throw Problem.conflict("该运行已取消或接待模式已变化");
    return prepare(a, Db.text(run, "conversationId"), orderId, reason, "run_" + run.get("id"));
  }

  @Transactional
  public Map<String, Object> confirm(Actor a, String id, int version, String key) {
    if (a.staff()) throw new Problem(403, "customer_required", "只有买家本人可以确认申请");
    var draft = draft(a, id);
    if (!ItemAftersaleService.items(draft).isEmpty())
      return itemService.confirm(a, id, version, key);
    identity.order(a, Db.text(draft, "orderId"), true);
    draft = db.one("select * from aftersale_draft where id=? for update", id);
    var existing = db.optional("select * from aftersale_case where draft_id=?", id);
    if (existing.isPresent()) {
      if (!key.equals(existing.get().get("confirmationKey"))
          || version != Db.number(draft, "draftVersion")) throw Problem.conflict("申请已确认，请查看原申请");
      return existing.get();
    }
    if (!draft.get("status").equals("AWAITING_CONFIRMATION")
        || version != Db.number(draft, "draftVersion")) throw Problem.conflict("草案版本已变化");
    if (Db.number(draft, "expiresAt") < Json.now()) throw Problem.conflict("草案已过期，请重新准备申请");
    var order = identity.order(a, Db.text(draft, "orderId"), false);
    if (Db.number(order, "version") != Db.number(draft, "orderVersion")
        || !RULE_VERSION.equals(draft.get("policyVersion")))
      throw Problem.conflict("订单或规则已变化，请重新核对并生成草案");
    if (!Boolean.TRUE.equals(eligibility(a, Db.text(draft, "orderId")).get("eligible")))
      throw Problem.conflict("当前订单不允许提交该申请");
    long amount = Db.number(draft, "amountMinor");
    if (db.update(
            "update shop_order set reserved_minor=reserved_minor+?,version=version+1 where id=? and"
                + " version=? and paid_minor-refunded_minor-reserved_minor>=?",
            amount,
            order.get("id"),
            order.get("version"),
            amount)
        != 1) throw Problem.conflict("可退金额已变化");
    String caseId = Json.id();
    long now = Json.now();
    db.update(
        "insert into"
            + " aftersale_case(id,tenant_id,shop_id,customer_id,draft_id,order_id,operation,reason,amount_minor,currency,status,confirmation_key,created_at,updated_at)"
            + " values(?,?,?,?,?,?,?,?,?,?,'UNDER_REVIEW',?,?,?)",
        caseId,
        a.tenantId(),
        a.shopId(),
        a.id(),
        id,
        draft.get("orderId"),
        draft.get("operation"),
        draft.get("reason"),
        amount,
        draft.get("currency"),
        key,
        now,
        now);
    db.update("update aftersale_draft set status='CONFIRMED' where id=?", id);
    db.audit(
        a.tenantId(),
        a.id(),
        "aftersale.confirmed",
        caseId,
        Map.of("draftId", id, "version", version));
    return detail(a, caseId);
  }

  @Transactional
  public Map<String, Object> review(Actor a, String id, boolean approved, String note) {
    if (!a.admin()) throw new Problem(403, "forbidden", "仅售后审核员或主管可以审核");
    var c = detail(a, id);
    identity.order(a, Db.text(c, "orderId"), true);
    c = db.one("select * from aftersale_case where id=? for update", id);
    if (!c.get("status").equals("UNDER_REVIEW")) {
      if (Objects.equals(c.get("reviewerId"), a.id())
          && Objects.equals(c.get("reviewNote"), note)
          && (!c.get("status").equals("REJECTED")) == approved) return detail(a, id);
      throw Problem.conflict("申请已被审核或状态已变化");
    }
    String next =
        approved
            ? (Set.of("CANCEL", "PARTIAL_REFUND", "REPLACEMENT").contains(c.get("operation"))
                ? "PROCESSING"
                : "WAITING_RETURN")
            : "REJECTED";
    db.update(
        "update aftersale_case set status=?,reviewer_id=?,review_note=?,updated_at=? where id=?",
        next,
        a.id(),
        note,
        Json.now(),
        id);
    if (!approved) {
      itemService.release(c, false);
      db.update(
          "update shop_order set reserved_minor=reserved_minor-?,version=version+1 where id=?",
          c.get("amountMinor"),
          c.get("orderId"));
    } else if (Set.of("CANCEL", "PARTIAL_REFUND", "REPLACEMENT").contains(c.get("operation"))) {
      var o = identity.order(a, Db.text(c, "orderId"), false);
      if (c.get("operation").equals("CANCEL") && !o.get("status").equals("PAID"))
        throw Problem.conflict("订单已发货或状态变化，不能按未发货取消处理");
      command(a, c);
    }
    db.audit(
        a.tenantId(), a.id(), "aftersale.reviewed", id, Map.of("approved", approved, "note", note));
    return detail(a, id);
  }

  @Transactional
  public Map<String, Object> receiveReturn(Actor a, String id) {
    if (!a.admin()) throw new Problem(403, "forbidden", "需要售后审核权限");
    var c = detail(a, id);
    identity.order(a, Db.text(c, "orderId"), true);
    c = db.one("select * from aftersale_case where id=? for update", id);
    if (!c.get("status").equals("WAITING_RETURN")) throw Problem.conflict("申请不在等待退件状态");
    db.update(
        "update aftersale_case set status='PROCESSING',updated_at=? where id=?", Json.now(), id);
    command(a, c);
    db.audit(a.tenantId(), a.id(), "aftersale.return_received", id, Map.of());
    return detail(a, id);
  }

  private void command(Actor a, Map<String, Object> c) {
    String id = Json.id();
    long now = Json.now();
    db.update(
        "insert into"
            + " action_command(id,tenant_id,shop_id,case_id,order_id,operation,amount_minor,status,external_id,created_at,updated_at)"
            + " values(?,?,?,?,?,?,?,'CREATED',?,?,?)",
        id,
        a.tenantId(),
        a.shopId(),
        c.get("id"),
        c.get("orderId"),
        c.get("operation"),
        c.get("amountMinor"),
        "SUP-" + id,
        now,
        now);
    db.update(
        "update action_command set currency=?,quote_id=(select quote_id from aftersale_draft where"
            + " id=?) where id=?",
        c.get("currency"),
        c.get("draftId"),
        id);
    db.update(
        "insert into"
            + " outbox_event(id,tenant_id,aggregate_id,event_type,payload,status,available_at,created_at)"
            + " values(?,?,?,'aftersale.execute',?,'PENDING',?,?)",
        Json.id(),
        a.tenantId(),
        id,
        Json.write(Map.of("commandId", id)),
        now,
        now);
  }

  public Map<String, Object> draft(Actor a, String id) {
    var d =
        db.one(
            "select * from aftersale_draft where id=? and tenant_id=? and shop_id=?",
            id,
            a.tenantId(),
            a.shopId());
    if (!a.staff() && !a.id().equals(d.get("customerId"))) throw Problem.missing();
    return d;
  }

  public List<Map<String, Object>> list(Actor a) {
    return db.list(
        "select * from aftersale_case where tenant_id=? and shop_id=?"
            + (a.staff() ? "" : " and customer_id=?")
            + " order by created_at desc",
        a.staff()
            ? new Object[] {a.tenantId(), a.shopId()}
            : new Object[] {a.tenantId(), a.shopId(), a.id()});
  }

  public Map<String, Object> detail(Actor a, String id) {
    var c =
        db.one(
            "select * from aftersale_case where id=? and tenant_id=? and shop_id=?",
            id,
            a.tenantId(),
            a.shopId());
    if (!a.staff() && !a.id().equals(c.get("customerId"))) throw Problem.missing();
    c.put(
        "commands",
        db.list(
            "select c.*,e.status as delivery_status,e.attempts from action_command c left join"
                + " outbox_event e on e.aggregate_id=c.id where c.case_id=? order by c.created_at",
            id));
    c.put("deliveries", db.list("select * from replacement_delivery where case_id=?", id));
    return c;
  }

  private String blankNull(String value) {
    return value == null || value.isBlank() ? null : value;
  }
}
