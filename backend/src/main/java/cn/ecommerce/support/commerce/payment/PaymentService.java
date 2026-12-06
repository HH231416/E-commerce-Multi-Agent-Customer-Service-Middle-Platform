package cn.ecommerce.support.commerce.payment;

import cn.ecommerce.support.commerce.MallRules;
import cn.ecommerce.support.commerce.inventory.InventoryService;
import cn.ecommerce.support.commerce.order.MallOrderService;
import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PaymentService {
  private final Db db;
  private final IdentityService identity;
  private final PaymentGateway gateway;
  private final TransactionTemplate tx;
  private final MallOrderService orders;
  private final InventoryService inventory;

  public PaymentService(
      Db db,
      IdentityService identity,
      PaymentGateway gateway,
      TransactionTemplate tx,
      MallOrderService orders,
      InventoryService inventory) {
    this.db = db;
    this.identity = identity;
    this.gateway = gateway;
    this.tx = tx;
    this.orders = orders;
    this.inventory = inventory;
  }

  public Map<String, Object> configuration() {
    return Map.of("mode", gateway.mode(), "sandbox", gateway.mode().equals("sandbox"));
  }

  @Transactional
  public Map<String, Object> create(Actor a, String orderId) {
    MallRules.buyer(a);
    var o = identity.order(a, orderId, true);
    MallOrderService.local(o);
    var old = db.optional("select * from payment_order where order_id=?", orderId);
    if (old.isPresent()) return view(old.get());
    if (!o.get("status").equals("PENDING_PAYMENT") || Db.number(o, "expiresAt") <= Json.now())
      throw Problem.conflict("订单不可支付或已超时");
    if (gateway.mode().equals("disabled"))
      throw new Problem(503, "payment_unavailable", "支付渠道尚未配置");
    String id = Json.id();
    long now = Json.now();
    db.update(
        "insert into"
            + " payment_order(id,order_id,tenant_id,shop_id,provider,status,amount_minor,currency,created_at,updated_at)"
            + " values(?,?,?,?,?,'CREATED',?,'CNY',?,?)",
        id,
        orderId,
        a.tenantId(),
        a.shopId(),
        gateway.mode(),
        o.get("totalMinor"),
        now,
        now);
    return view(db.one("select * from payment_order where id=?", id));
  }

  public Map<String, Object> operate(Actor a, String orderId, String operation) {
    MallRules.buyer(a);
    identity.order(a, orderId, false);
    if (!Set.of("submit", "query", "close").contains(operation)) throw Problem.bad("支付操作无效");
    var p = db.one("select * from payment_order where order_id=?", orderId);
    if (p.get("provider").equals("sandbox")) {
      if (!gateway.mode().equals("sandbox")) throw Problem.conflict("当前环境禁止沙箱支付操作");
      tx.executeWithoutResult(
          s -> {
            var o = lockOrder(orderId);
            var current = db.one("select * from payment_order where id=? for update", p.get("id"));
            if (operation.equals("submit") && current.get("status").equals("CREATED")) {
              if (Db.number(o, "expiresAt") <= Json.now()
                  || !o.get("status").equals("PENDING_PAYMENT"))
                throw Problem.conflict("订单不可支付或已超时");
              apply(
                  current,
                  Map.of(
                      "merchantId",
                      gateway.merchant(),
                      "paymentId",
                      p.get("id"),
                      "amountMinor",
                      p.get("amountMinor"),
                      "currency",
                      p.get("currency"),
                      "status",
                      "PAID",
                      "providerId",
                      "sandbox-" + p.get("id")),
                  "sandbox-pay-" + p.get("id"));
            } else if (operation.equals("close") && current.get("status").equals("CREATED")) {
              db.update(
                  "update payment_order set status='CLOSED',updated_at=? where id=?",
                  Json.now(),
                  p.get("id"));
              orders.closeUnpaid(o, a.id());
            }
          });
    } else perform(Db.text(p, "id"), operation);
    return view(db.one("select * from payment_order where id=?", p.get("id")));
  }

  // 租约落库后离开事务发起渠道请求；崩溃后按原支付单号查询，绝不自动新建资金请求号。
  public void perform(String id, String requested) {
    var initial = db.one("select * from payment_order where id=?", id);
    String actual =
        tx.execute(
            s -> {
              lockOrder(Db.text(initial, "orderId"));
              var p = db.one("select * from payment_order where id=? for update", id);
              if (Set.of("PAID", "CLOSED", "REVIEW").contains(p.get("status"))) return null;
              if (Db.number(p, "leaseUntil") > Json.now()) throw Problem.conflict("支付操作处理中，请稍后查询");
              String op =
                  requested.equals("submit") && !p.get("status").equals("CREATED")
                      ? "query"
                      : requested;
              var o = db.one("select * from shop_order where id=?", p.get("orderId"));
              if (op.equals("submit") && Db.number(o, "expiresAt") <= Json.now()) op = "close";
              db.update(
                  "update payment_order set status='PROCESSING',lease_until=?,updated_at=? where"
                      + " id=?",
                  Json.now() + 30_000,
                  Json.now(),
                  id);
              return op;
            });
    if (actual == null) return;
    try {
      var result = gateway.request(actual, initial, null);
      tx.executeWithoutResult(
          s -> {
            lockOrder(Db.text(initial, "orderId"));
            var p = db.one("select * from payment_order where id=? for update", id);
            apply(p, result, "query-" + Json.id());
            attempt(id, actual, "CONFIRMED", "");
          });
    } catch (RuntimeException e) {
      tx.executeWithoutResult(
          s -> {
            lockOrder(Db.text(initial, "orderId"));
            db.update(
                "update payment_order set"
                    + " status='UNKNOWN',lease_until=0,next_attempt_at=?,error='渠道结果暂不能确认，请按原支付单查询',updated_at=?"
                    + " where id=? and status not in ('PAID','CLOSED','REVIEW')",
                Json.now() + 30_000,
                Json.now(),
                id);
            attempt(id, actual, "UNKNOWN", "渠道结果未确认");
          });
      throw e;
    }
  }

  public void callback(String timestamp, String signature, String raw) {
    if (raw.length() > 65536) throw Problem.bad("通知过大");
    gateway.verify(timestamp, signature, raw);
    var result = Json.map(raw);
    String id = Db.text(result, "paymentId"),
        event = MallRules.text(Db.text(result, "eventId"), 120, "通知号");
    tx.executeWithoutResult(
        s -> {
          var initial = db.one("select * from payment_order where id=?", id);
          lockOrder(Db.text(initial, "orderId"));
          apply(db.one("select * from payment_order where id=? for update", id), result, event);
        });
  }

  private void apply(Map<String, Object> p, Map<String, Object> result, String event) {
    if (!Objects.equals(result.get("merchantId"), gateway.merchant())
        || !Objects.equals(result.get("paymentId"), p.get("id"))
        || !(result.get("amountMinor") instanceof Number amount)
        || amount.longValue() != Db.number(p, "amountMinor")
        || !Objects.equals(result.get("currency"), p.get("currency")))
      throw Problem.conflict("支付商户号、交易号、金额或币种不匹配");
    String status = Db.text(result, "status");
    if (!Set.of("PAID", "PENDING", "CLOSED").contains(status)) throw Problem.bad("支付结果状态无效");
    String digest = cn.ecommerce.support.aftersale.CommandService.hash(Json.write(result));
    var old = db.optional("select * from payment_notification where id=?", event);
    if (old.isPresent()) {
      if (!digest.equals(old.get().get("payloadHash"))) throw Problem.conflict("通知号内容冲突");
      return;
    }
    db.update(
        "insert into payment_notification(id,payment_id,payload_hash,status,created_at)"
            + " values(?,?,?,?,?)",
        event,
        p.get("id"),
        digest,
        status,
        Json.now());
    if (p.get("status").equals("PAID")) return; // 乱序的待支付/关闭通知不能覆盖已支付事实。
    if (p.get("status").equals("REVIEW")) return;
    var o = db.one("select * from shop_order where id=?", p.get("orderId"));
    String providerId = Db.text(result, "providerId");
    if (status.equals("PAID")) {
      MallRules.text(providerId, 120, "渠道交易号");
      if (o.get("status").equals("CANCELLED") || p.get("status").equals("CLOSED")) {
        // 关闭后渠道报告到账，不能复活已释放库存的订单；保留资金事实并阻断自动履约。
        db.update(
            "update payment_order set"
                + " status='REVIEW',provider_id=?,lease_until=0,error='关单后到账，需核验渠道并人工原路退款',updated_at=?"
                + " where id=?",
            providerId,
            Json.now(),
            p.get("id"));
        db.update(
            "update shop_order set payment_status='REVIEW',version=version+1 where id=?",
            o.get("id"));
        db.audit(
            Db.text(o, "tenantId"),
            "payment",
            "payment.late_receipt",
            Db.text(o, "id"),
            Map.of("paymentId", p.get("id")));
        return;
      }
      if (!o.get("status").equals("PENDING_PAYMENT")) throw Problem.conflict("订单状态不允许支付入账");
      db.update(
          "update payment_order set"
              + " status='PAID',provider_id=?,lease_until=0,error=null,updated_at=? where id=?",
          providerId,
          Json.now(),
          p.get("id"));
      db.update(
          "update shop_order set"
              + " status='PAID',payment_status='PAID',paid_minor=total_minor,tracking='已付款，等待仓库发货',version=version+1"
              + " where id=?",
          o.get("id"));
      db.audit(
          Db.text(o, "tenantId"),
          "payment",
          "payment.paid",
          Db.text(o, "id"),
          Map.of("provider", p.get("provider"), "paymentId", p.get("id")));
    } else if (status.equals("CLOSED")) {
      db.update(
          "update payment_order set status='CLOSED',lease_until=0,error=null,updated_at=? where"
              + " id=?",
          Json.now(),
          p.get("id"));
      orders.closeUnpaid(o, "payment");
    } else if (!p.get("status").equals("CLOSED")) {
      String url = Db.text(result, "checkoutUrl");
      if (!url.isBlank() && (!url.startsWith("https://") || url.length() > 2000))
        throw Problem.bad("支付链接必须为HTTPS");
      db.update(
          "update payment_order set"
              + " status='PENDING',checkout_url=?,lease_until=0,next_attempt_at=?,error=null,updated_at=?"
              + " where id=?",
          url,
          Json.now() + 30_000,
          Json.now(),
          p.get("id"));
    }
  }

  /** 在已有售后命令的订单锁内调用，退款额度包含所有在途退款。 */
  public void prepareRefund(Map<String, Object> command) {
    if (Db.number(command, "amountMinor") == 0) return;
    var p =
        db.one("select * from payment_order where order_id=? for update", command.get("orderId"));
    if (db.count("select count(*) from refund_order where command_id=?", command.get("id")) > 0)
      return;
    if (!p.get("status").equals("PAID")) throw Problem.conflict("原支付单不是已付款状态");
    long pending =
        db.count(
            "select coalesce(sum(amount_minor),0) from refund_order where payment_id=? and status"
                + " in ('CREATED','UNKNOWN','PROCESSING')",
            p.get("id"));
    if (Db.number(p, "refundedMinor") + pending + Db.number(command, "amountMinor")
        > Db.number(p, "amountMinor")) throw Problem.conflict("退款超过原支付额度");
    db.update(
        "insert into"
            + " refund_order(id,payment_id,command_id,amount_minor,status,created_at,updated_at)"
            + " values(?,?,?,?,'CREATED',?,?)",
        Json.id(),
        p.get("id"),
        command.get("id"),
        command.get("amountMinor"),
        Json.now(),
        Json.now());
    db.update(
        "update shop_order set refund_status='PROCESSING' where id=?", command.get("orderId"));
  }

  public void executeRefund(String id) {
    var r = db.one("select * from refund_order where id=?", id);
    var p = db.one("select * from payment_order where id=?", r.get("paymentId"));
    String operation =
        tx.execute(
            s -> {
              lockOrder(Db.text(p, "orderId"));
              var current = db.one("select * from refund_order where id=? for update", id);
              if (Set.of("SUCCEEDED", "FAILED").contains(current.get("status"))) return null;
              // PROCESSING/UNKNOWN 只能查原退款号；安全重试不产生新退款。
              String op = current.get("status").equals("CREATED") ? "submit" : "query";
              if (current.get("status").equals("PROCESSING")
                  && Db.number(current, "updatedAt") > Json.now() - 30_000) return null;
              db.update(
                  "update refund_order set status='PROCESSING',updated_at=? where id=?",
                  Json.now(),
                  id);
              return op;
            });
    if (operation == null) return;
    try {
      Map<String, Object> result;
      if (p.get("provider").equals("sandbox") && gateway.mode().equals("sandbox"))
        result =
            Map.of(
                "merchantId",
                gateway.merchant(),
                "paymentId",
                p.get("id"),
                "refundId",
                id,
                "amountMinor",
                r.get("amountMinor"),
                "currency",
                p.get("currency"),
                "status",
                "SUCCEEDED",
                "providerId",
                "sandbox-refund-" + id);
      else result = gateway.request(operation, p, r);
      tx.executeWithoutResult(
          s -> {
            lockOrder(Db.text(p, "orderId"));
            var current = db.one("select * from refund_order where id=? for update", id);
            if (!Objects.equals(result.get("merchantId"), gateway.merchant())
                || !Objects.equals(result.get("paymentId"), p.get("id"))
                || !id.equals(result.get("refundId"))
                || !(result.get("amountMinor") instanceof Number n)
                || n.longValue() != Db.number(r, "amountMinor")
                || !Objects.equals(result.get("currency"), p.get("currency")))
              throw Problem.conflict("退款渠道结果金额、商户或交易号不匹配");
            String status = Db.text(result, "status");
            if (!Set.of("SUCCEEDED", "FAILED", "PENDING").contains(status))
              throw Problem.bad("退款结果无效");
            if (Set.of("SUCCEEDED", "FAILED").contains(current.get("status"))) return;
            if (status.equals("SUCCEEDED")) {
              MallRules.text(Db.text(result, "providerId"), 120, "退款渠道号");
              if (db.update(
                      "update payment_order set refunded_minor=refunded_minor+?,updated_at=? where"
                          + " id=? and refunded_minor+?<=amount_minor",
                      r.get("amountMinor"),
                      Json.now(),
                      p.get("id"),
                      r.get("amountMinor"))
                  != 1) throw Problem.conflict("渠道退款累计超额");
            }
            db.update(
                "update refund_order set status=?,provider_id=?,updated_at=? where id=?",
                status.equals("PENDING") ? "UNKNOWN" : status,
                Db.text(result, "providerId"),
                Json.now(),
                id);
            attempt(Db.text(p, "id"), "refund-" + operation, status, "");
            if (status.equals("SUCCEEDED") && Db.text(r, "commandId").startsWith("late-")) {
              db.update(
                  "update payment_order set status='LATE_REFUNDED',error=null where id=?",
                  p.get("id"));
              db.update(
                  "update shop_order set payment_status='LATE_REFUNDED' where id=?",
                  p.get("orderId"));
            }
          });
    } catch (RuntimeException e) {
      tx.executeWithoutResult(
          s -> {
            lockOrder(Db.text(p, "orderId"));
            db.update(
                "update refund_order set status='UNKNOWN',updated_at=? where id=? and status not in"
                    + " ('SUCCEEDED','FAILED')",
                Json.now(),
                id);
            attempt(Db.text(p, "id"), "refund-" + operation, "UNKNOWN", "退款结果待查询");
          });
      throw e;
    }
  }

  public void requireRefundFact(Map<String, Object> command, String status) {
    if (Db.number(command, "amountMinor") == 0) return;
    var r = db.one("select * from refund_order where command_id=?", command.get("id"));
    if (!status.equals("UNKNOWN") && !status.equals(r.get("status")))
      throw Problem.conflict("退款命令结果必须与原支付渠道退款事实一致");
    if (status.equals("SUCCEEDED")) {
      if (command.get("operation").equals("CANCEL"))
        inventory.finish(Db.text(command, "orderId"), false, "refund");
      var o = db.one("select * from shop_order where id=?", command.get("orderId"));
      db.update(
          "update shop_order set refund_status=? where id=?",
          Db.number(o, "refundedMinor") + Db.number(command, "amountMinor")
                  == Db.number(o, "paidMinor")
              ? "FULL"
              : "PARTIAL",
          command.get("orderId"));
    } else if (status.equals("FAILED"))
      db.update(
          "update shop_order set refund_status=case when refunded_minor>0 then 'PARTIAL' else"
              + " 'NONE' end where id=?",
          command.get("orderId"));
  }

  @Transactional
  public Map<String, Object> refundLate(Actor a, String paymentId) {
    MallRules.admin(a);
    var initial =
        db.one(
            "select * from payment_order where id=? and tenant_id=? and shop_id=?",
            paymentId,
            a.tenantId(),
            a.shopId());
    var o = identity.order(a, Db.text(initial, "orderId"), true);
    var p = db.one("select * from payment_order where id=? for update", paymentId);
    var existing =
        db.optional("select * from refund_order where command_id=?", "late-" + paymentId);
    if (existing.isPresent()) return existing.get();
    if (!p.get("status").equals("REVIEW") || !o.get("status").equals("CANCELLED"))
      throw Problem.conflict("只有已关闭订单的异常到账可申请此退款");
    String id = Json.id();
    db.update(
        "insert into"
            + " refund_order(id,payment_id,command_id,amount_minor,status,created_at,updated_at)"
            + " values(?,?,?,?,'CREATED',?,?)",
        id,
        paymentId,
        "late-" + paymentId,
        p.get("amountMinor"),
        Json.now(),
        Json.now());
    db.audit(
        a.tenantId(), a.id(), "payment.late_refund.requested", paymentId, Map.of("refundId", id));
    return db.one("select * from refund_order where id=?", id);
  }

  public List<Map<String, Object>> operations(Actor a, String kind) {
    MallRules.admin(a);
    return switch (kind) {
      case "payments" ->
          db.list(
              "select * from payment_order where tenant_id=? and shop_id=? order by created_at desc"
                  + " limit 200",
              a.tenantId(),
              a.shopId());
      case "refunds" ->
          db.list(
              "select r.*,p.order_id,p.provider from refund_order r join payment_order p on"
                  + " p.id=r.payment_id where p.tenant_id=? and p.shop_id=? order by r.created_at"
                  + " desc limit 200",
              a.tenantId(),
              a.shopId());
      case "notifications" ->
          db.list(
              "select n.* from payment_notification n join payment_order p on p.id=n.payment_id"
                  + " where p.tenant_id=? and p.shop_id=? order by n.created_at desc limit 200",
              a.tenantId(),
              a.shopId());
      default -> throw Problem.bad("查询类型无效");
    };
  }

  public void queryByAdmin(Actor a, String kind, String id) {
    MallRules.admin(a);
    if (kind.equals("payments")) {
      var p =
          db.one(
              "select * from payment_order where id=? and tenant_id=? and shop_id=?",
              id,
              a.tenantId(),
              a.shopId());
      if (p.get("provider").equals("http")) perform(id, "query");
    } else if (kind.equals("refunds")) {
      db.one(
          "select r.id from refund_order r join payment_order p on p.id=r.payment_id where r.id=?"
              + " and p.tenant_id=? and p.shop_id=?",
          id,
          a.tenantId(),
          a.shopId());
      executeRefund(id);
    } else throw Problem.bad("不支持的对账对象");
    db.audit(a.tenantId(), a.id(), "payment.reconcile", id, Map.of("kind", kind));
  }

  public void expire(String orderId) {
    var o = db.one("select * from shop_order where id=?", orderId);
    if (!o.get("status").equals("PENDING_PAYMENT") || Db.number(o, "expiresAt") > Json.now())
      return;
    var p = db.optional("select * from payment_order where order_id=?", orderId);
    if (p.isPresent()
        && p.get().get("provider").equals("http")
        && !Set.of("CREATED", "CLOSED").contains(p.get().get("status"))) {
      if (Db.number(p.get(), "nextAttemptAt") > Json.now()) return;
      perform(Db.text(p.get(), "id"), "close");
      return;
    }
    tx.executeWithoutResult(
        s -> {
          var current = lockOrder(orderId);
          var payment = db.optional("select * from payment_order where order_id=?", orderId);
          if (payment.isEmpty()
              || Set.of("CREATED", "CLOSED").contains(payment.get().get("status")))
            orders.closeUnpaid(current, "expiry");
        });
  }

  private Map<String, Object> lockOrder(String id) {
    return db.one("select * from shop_order where id=? for update", id);
  }

  private Map<String, Object> view(Map<String, Object> p) {
    var v = new LinkedHashMap<String, Object>();
    for (String k :
        List.of(
            "id",
            "orderId",
            "provider",
            "status",
            "amountMinor",
            "currency",
            "checkoutUrl",
            "refundedMinor",
            "error")) v.put(k, p.get(k));
    return v;
  }

  private void attempt(String id, String operation, String status, String detail) {
    db.update(
        "insert into payment_attempt(id,payment_id,operation,status,detail,created_at)"
            + " values(?,?,?,?,?,?)",
        Json.id(),
        id,
        operation,
        status,
        detail,
        Json.now());
  }
}
