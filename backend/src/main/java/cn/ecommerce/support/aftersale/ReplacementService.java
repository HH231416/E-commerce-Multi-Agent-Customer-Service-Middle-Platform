package cn.ecommerce.support.aftersale;

import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.integration.CommerceConnector;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ReplacementService {
  private final Db db;
  private final IdentityService identity;
  private final ItemAftersaleService items;
  private final CommerceConnector connector;
  private final TransactionTemplate tx;
  private final cn.ecommerce.support.commerce.inventory.InventoryService inventory;

  public ReplacementService(
      Db db,
      IdentityService identity,
      ItemAftersaleService items,
      CommerceConnector connector,
      TransactionTemplate tx,
      cn.ecommerce.support.commerce.inventory.InventoryService inventory) {
    this.db = db;
    this.identity = identity;
    this.items = items;
    this.connector = connector;
    this.tx = tx;
    this.inventory = inventory;
  }

  public Map<String, Object> ship(Actor a, String caseId, String carrier, String tracking) {
    if (!a.admin()) throw new Problem(403, "forbidden", "发货需授权员工操作");
    var c = owned(a, caseId);
    var delivery = db.one("select * from replacement_delivery where case_id=?", caseId);
    if (!delivery.get("status").equals("READY")) {
      if (carrier.equals(delivery.get("carrier")) && tracking.equals(delivery.get("trackingNo")))
        return delivery;
      throw Problem.conflict("该售后已发货");
    }
    if (remoteOrder(Db.text(c, "orderId"))) {
      var command =
          db.one("select * from action_command where case_id=? and status='SUCCEEDED'", caseId);
      var result =
          connector.request(
              "POST",
              "/aftersale-commands/"
                  + CommerceConnector.encode(Db.text(command, "externalId"))
                  + "/delivery",
              a.tenantId(),
              a.shopId(),
              a.id(),
              Map.of("carrier", carrier, "trackingNo", tracking),
              "delivery-" + command.get("externalId"));
      if (!"SHIPPED".equals(result.get("status"))
          || !carrier.equals(result.get("carrier"))
          || !tracking.equals(result.get("trackingNo")))
        throw Problem.conflict("远程发货结果不匹配，请按原请求重试查询");
    }
    return tx.execute(s -> shipLocal(a, caseId, carrier, tracking));
  }

  private Map<String, Object> shipLocal(Actor a, String caseId, String carrier, String tracking) {
    if (!a.admin()) throw new Problem(403, "forbidden", "发货需授权员工操作");
    var c =
        db.one(
            "select * from aftersale_case where id=? and tenant_id=? and shop_id=?",
            caseId,
            a.tenantId(),
            a.shopId());
    identity.order(a, Db.text(c, "orderId"), true);
    var d = db.one("select * from replacement_delivery where case_id=? for update", caseId);
    if (!d.get("status").equals("READY")) {
      if (carrier.equals(d.get("carrier")) && tracking.equals(d.get("trackingNo"))) return d;
      throw Problem.conflict("该售后已发货");
    }
    if (!remoteOrder(Db.text(c, "orderId")))
      for (var item :
          ItemAftersaleService.items(c).stream()
              .sorted(java.util.Comparator.comparing(i -> i.get("itemId").toString()))
              .toList()) {
        var oi =
            db.one(
                "select * from order_item where id=? and order_id=?",
                item.get("itemId"),
                c.get("orderId"));
        if (oi.get("skuId") != null) {
          inventory.replacement(
              Db.text(oi, "skuId"),
              ((Number) item.get("quantity")).intValue(),
              "replacement-" + caseId + "-" + oi.get("id"),
              a.id());
          continue;
        }
        if (db.update(
                "update product set stock=stock-? where id=? and tenant_id=? and shop_id=? and"
                    + " stock>=?",
                item.get("quantity"),
                oi.get("productId"),
                a.tenantId(),
                a.shopId(),
                item.get("quantity"))
            != 1) throw Problem.conflict("补发库存不足，不能发货");
      }
    db.update(
        "update replacement_delivery set"
            + " status='SHIPPED',carrier=?,tracking_no=?,version=version+1,updated_at=? where id=?",
        carrier,
        tracking,
        Json.now(),
        d.get("id"));
    db.update(
        "update aftersale_case set status='WAITING_DELIVERY',updated_at=? where id=?",
        Json.now(),
        caseId);
    db.audit(
        a.tenantId(),
        a.id(),
        "replacement.shipped",
        caseId,
        Map.of("carrier", carrier, "tracking", tracking));
    return db.one("select * from replacement_delivery where case_id=?", caseId);
  }

  public void received(Actor a, String caseId) {
    var c = owned(a, caseId);
    if (a.staff() || !a.id().equals(c.get("customerId")))
      throw new Problem(403, "customer_required", "只有买家本人可确认签收");
    var delivery = db.one("select * from replacement_delivery where case_id=?", caseId);
    if (delivery.get("status").equals("DELIVERED")) return;
    if (!delivery.get("status").equals("SHIPPED")) throw Problem.conflict("当前未发货，不能确认签收");
    if (remoteOrder(Db.text(c, "orderId"))) {
      var command =
          db.one("select * from action_command where case_id=? and status='SUCCEEDED'", caseId);
      var result =
          connector.request(
              "POST",
              "/aftersale-commands/"
                  + CommerceConnector.encode(Db.text(command, "externalId"))
                  + "/received",
              a.tenantId(),
              a.shopId(),
              a.id(),
              Map.of(),
              "receipt-" + command.get("externalId"));
      if (!"DELIVERED".equals(result.get("status"))) throw Problem.conflict("交易系统尚未确认签收");
    }
    tx.executeWithoutResult(s -> receivedLocal(a, caseId));
  }

  private Map<String, Object> owned(Actor a, String id) {
    return db.one(
        "select * from aftersale_case where id=? and tenant_id=? and shop_id=?",
        id,
        a.tenantId(),
        a.shopId());
  }

  private boolean remoteOrder(String id) {
    return connector.remote()
        && db.count("select count(*) from shop_order where id=? and source_system='LOCAL_MALL'", id)
            == 0;
  }

  private void receivedLocal(Actor a, String caseId) {
    var c =
        db.one(
            "select * from aftersale_case where id=? and tenant_id=? and shop_id=?",
            caseId,
            a.tenantId(),
            a.shopId());
    if (a.staff() || !a.id().equals(c.get("customerId")))
      throw new Problem(403, "customer_required", "只有买家本人可确认签收");
    identity.order(a, Db.text(c, "orderId"), true);
    var d = db.one("select * from replacement_delivery where case_id=? for update", caseId);
    if (d.get("status").equals("DELIVERED")) return;
    if (!d.get("status").equals("SHIPPED")) throw Problem.conflict("当前未发货，不能确认签收");
    items.release(c, true);
    db.update(
        "update replacement_delivery set status='DELIVERED',version=version+1,updated_at=? where"
            + " id=?",
        Json.now(),
        d.get("id"));
    db.update(
        "update aftersale_case set status='COMPLETED',updated_at=? where id=?", Json.now(), caseId);
    db.audit(a.tenantId(), a.id(), "replacement.received", caseId, Map.of());
  }
}
