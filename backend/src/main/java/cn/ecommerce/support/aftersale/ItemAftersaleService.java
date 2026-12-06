package cn.ecommerce.support.aftersale;

import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 订单项级服务：金额按服务端实付分摊，退款与履约数量分别预留。 */
@Service
public class ItemAftersaleService {
  private final Db db;
  private final IdentityService identity;

  public record Selection(String itemId, int quantity) {}

  public ItemAftersaleService(Db db, IdentityService identity) {
    this.db = db;
    this.identity = identity;
  }

  @Transactional
  public Map<String, Object> prepare(
      Actor a,
      String conversation,
      String orderId,
      String operation,
      List<Selection> selections,
      String reason,
      String key) {
    if (a.staff()) throw new Problem(403, "customer_required", "仅买家本人可准备申请");
    if (!Set.of("PARTIAL_REFUND", "EXCHANGE", "REPLACEMENT").contains(operation))
      throw Problem.bad("不支持的订单项售后类型");
    if (selections == null || selections.isEmpty() || selections.size() > 20)
      throw Problem.bad("请选择订单项与数量");
    if (selections.stream()
        .anyMatch(i -> i == null || i.itemId() == null || i.itemId().isBlank() || i.quantity() < 1))
      throw Problem.bad("订单项或数量无效");
    if (conversation != null && !conversation.isBlank())
      identity.conversation(a, conversation, true);
    var order = identity.order(a, orderId, true);
    if (!order.get("status").equals("DELIVERED")
        || order.get("signedAt") == null
        || Json.now() - Db.number(order, "signedAt") > 7 * 86400000L)
      throw Problem.conflict("当前订单不在自助售后窗口内");
    var previous =
        db.optional(
            "select * from aftersale_draft where tenant_id=? and customer_id=? and request_key=?",
            a.tenantId(),
            a.id(),
            key);
    if (previous.isPresent()) {
      var d = previous.get();
      var stored = items(d);
      boolean same = stored.size() == selections.size();
      for (int i = 0; same && i < stored.size(); i++)
        same =
            Objects.equals(stored.get(i).get("itemId"), selections.get(i).itemId())
                && Db.number(stored.get(i), "quantity") == selections.get(i).quantity();
      if (!same
          || !orderId.equals(d.get("orderId"))
          || !operation.equals(d.get("operation"))
          || !reason.equals(d.get("reason"))
          || !Objects.equals(
              conversation == null || conversation.isBlank() ? null : conversation,
              d.get("conversationId"))) throw Problem.conflict("同一申请键不能变更内容");
      return d;
    }
    requireNoActive(orderId);
    Set<String> seen = new HashSet<>();
    List<Map<String, Object>> items = new ArrayList<>();
    long amount = 0;
    for (var selection : selections) {
      if (selection == null
          || selection.quantity() < 1
          || selection.itemId() == null
          || !seen.add(selection.itemId())) throw Problem.bad("数量无效或订单项重复");
      var item =
          db.one("select * from order_item where id=? and order_id=?", selection.itemId(), orderId);
      int available =
          (int)
              (Db.number(item, "quantity")
                  - Db.number(item, "servicedQuantity")
                  - Db.number(item, "reservedQuantity"));
      if (selection.quantity() > available) throw Problem.conflict("订单项剩余可售后数量不足");
      long paid = Db.number(item, "paidMinor"), quantity = Db.number(item, "quantity");
      long unit = paid / quantity;
      long value =
          Math.min(
              unit * selection.quantity()
                  + (selection.quantity() == available ? paid % quantity : 0),
              paid - Db.number(item, "refundedMinor") - Db.number(item, "reservedMinor"));
      long refund = operation.equals("PARTIAL_REFUND") ? value : 0;
      if (operation.equals("PARTIAL_REFUND") && refund <= 0) throw Problem.conflict("订单项无剩余可退金额");
      amount = Math.addExact(amount, refund);
      items.add(
          Map.of(
              "itemId",
              selection.itemId(),
              "quantity",
              selection.quantity(),
              "amountMinor",
              refund));
    }
    String json = Json.write(items);
    String id = Json.id();
    long now = Json.now();
    db.update(
        "insert into"
            + " aftersale_draft(id,tenant_id,shop_id,customer_id,conversation_id,order_id,operation,reason,amount_minor,currency,order_version,policy_version,status,request_key,expires_at,created_at,items_json)"
            + " values(?,?,?,?,?,?,?,?,?,?,?,?,'AWAITING_CONFIRMATION',?,?,?,?)",
        id,
        a.tenantId(),
        a.shopId(),
        a.id(),
        conversation,
        orderId,
        operation,
        reason,
        amount,
        order.get("currency"),
        order.get("version"),
        AftersaleService.RULE_VERSION,
        key,
        now + 900000,
        now,
        json);
    return db.one("select * from aftersale_draft where id=?", id);
  }

  @Transactional
  public Map<String, Object> confirm(Actor a, String id, int version, String key) {
    if (a.staff()) throw new Problem(403, "customer_required", "仅买家本人可以确认");
    var d =
        db.one(
            "select * from aftersale_draft where id=? and tenant_id=? and shop_id=? and"
                + " customer_id=?",
            id,
            a.tenantId(),
            a.shopId(),
            a.id());
    var o = identity.order(a, Db.text(d, "orderId"), true);
    d = db.one("select * from aftersale_draft where id=? for update", id);
    var existing = db.optional("select * from aftersale_case where draft_id=?", id);
    if (existing.isPresent()) {
      if (!key.equals(existing.get().get("confirmationKey"))
          || version != Db.number(d, "draftVersion")) throw Problem.conflict("草案已被确认");
      return existing.get();
    }
    requireNoActive(Db.text(o, "id"));
    if (!d.get("status").equals("AWAITING_CONFIRMATION")
        || version != Db.number(d, "draftVersion")
        || Db.number(d, "expiresAt") < Json.now()
        || Db.number(o, "version") != Db.number(d, "orderVersion"))
      throw Problem.conflict("草案或订单版本已变化");
    if (!o.get("status").equals("DELIVERED")
        || o.get("signedAt") == null
        || Json.now() - Db.number(o, "signedAt") > 7 * 86400000L) throw Problem.conflict("售后窗口已变化");
    for (var item : items(d)) {
      if (db.update(
              "update order_item set"
                  + " reserved_quantity=reserved_quantity+?,reserved_minor=reserved_minor+? where"
                  + " id=? and order_id=? and quantity-serviced_quantity-reserved_quantity>=? and"
                  + " paid_minor-refunded_minor-reserved_minor>=?",
              item.get("quantity"),
              item.get("amountMinor"),
              item.get("itemId"),
              o.get("id"),
              item.get("quantity"),
              item.get("amountMinor"))
          != 1) throw Problem.conflict("订单项配额已变化");
    }
    long amount = Db.number(d, "amountMinor");
    if (db.update(
            "update shop_order set reserved_minor=reserved_minor+?,version=version+1 where id=? and"
                + " paid_minor-refunded_minor-reserved_minor>=?",
            amount,
            o.get("id"),
            amount)
        != 1) throw Problem.conflict("可退金额不足");
    String caseId = Json.id();
    long now = Json.now();
    db.update(
        "insert into"
            + " aftersale_case(id,tenant_id,shop_id,customer_id,draft_id,order_id,operation,reason,amount_minor,currency,status,confirmation_key,created_at,updated_at,items_json)"
            + " values(?,?,?,?,?,?,?,?,?,?,'UNDER_REVIEW',?,?,?,?)",
        caseId,
        a.tenantId(),
        a.shopId(),
        a.id(),
        id,
        o.get("id"),
        d.get("operation"),
        d.get("reason"),
        amount,
        d.get("currency"),
        key,
        now,
        now,
        d.get("itemsJson"));
    db.update("update aftersale_draft set status='CONFIRMED' where id=?", id);
    db.audit(
        a.tenantId(),
        a.id(),
        "aftersale.item_confirmed",
        caseId,
        Map.of("operation", d.get("operation")));
    return db.one("select * from aftersale_case where id=?", caseId);
  }

  @SuppressWarnings("unchecked")
  public static List<Map<String, Object>> items(Map<String, Object> row) {
    return Json.read(
        Db.text(row, "itemsJson").isBlank() ? "[]" : Db.text(row, "itemsJson"), List.class);
  }

  public void release(Map<String, Object> c, boolean success) {
    for (var item : items(c)) {
      db.update(
          "update order_item set"
              + " reserved_quantity=reserved_quantity-?,reserved_minor=reserved_minor-?,serviced_quantity=serviced_quantity+?,refunded_minor=refunded_minor+?"
              + " where id=?",
          item.get("quantity"),
          item.get("amountMinor"),
          success ? item.get("quantity") : 0,
          success ? item.get("amountMinor") : 0,
          item.get("itemId"));
    }
  }

  public void requireNoActive(String order) {
    if (db.count(
            "select count(*) from aftersale_case where order_id=? and status not in"
                + " ('REJECTED','COMPLETED','FAILED')",
            order)
        > 0) throw Problem.conflict("该订单已有处理中售后，请完成后再申请");
  }
}
