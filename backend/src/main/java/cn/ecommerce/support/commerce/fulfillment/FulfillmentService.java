package cn.ecommerce.support.commerce.fulfillment;

import cn.ecommerce.support.commerce.MallRules;
import cn.ecommerce.support.commerce.inventory.InventoryService;
import cn.ecommerce.support.commerce.order.MallOrderService;
import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FulfillmentService {
  private final Db db;
  private final IdentityService identity;
  private final InventoryService inventory;

  public FulfillmentService(Db db, IdentityService identity, InventoryService inventory) {
    this.db = db;
    this.identity = identity;
    this.inventory = inventory;
  }

  @Transactional
  public Map<String, Object> ship(Actor a, String id, String carrier, String tracking, String key) {
    MallRules.admin(a);
    carrier = MallRules.text(carrier, 100, "承运商");
    tracking = MallRules.text(tracking, 120, "运单号");
    MallRules.text(key, 100, "发货请求键");
    var o = identity.order(a, id, true);
    MallOrderService.local(o);
    var old = db.optional("select * from shipment where order_id=?", id);
    if (old.isPresent()) {
      if (!carrier.equals(old.get().get("carrier"))
          || !tracking.equals(old.get().get("trackingNo"))) throw Problem.conflict("订单已使用其他运单发货");
      return old.get();
    }
    if (!o.get("status").equals("PAID")
        || !o.get("paymentStatus").equals("PAID")
        || Db.number(o, "reservedMinor") > 0
        || Db.number(o, "refundedMinor") > 0) throw Problem.conflict("订单未付款、正在售后或已退款，不能发货");
    if (db.count(
            "select count(*) from aftersale_case where order_id=? and status not in"
                + " ('COMPLETED','REJECTED','FAILED','CANCELLED')",
            id)
        > 0) throw Problem.conflict("订单有处理中的售后");
    inventory.finish(id, true, a.id());
    String shipment = Json.id();
    long now = Json.now();
    db.update(
        "insert into"
            + " shipment(id,order_id,tenant_id,shop_id,carrier,tracking_no,status,request_key,created_at,updated_at)"
            + " values(?,?,?,?,?,?,'SHIPPED',?,?,?)",
        shipment,
        id,
        a.tenantId(),
        a.shopId(),
        carrier,
        tracking,
        key,
        now,
        now);
    for (var i : db.list("select * from order_item where order_id=?", id))
      db.update(
          "insert into shipment_item(shipment_id,order_item_id,quantity) values(?,?,?)",
          shipment,
          i.get("id"),
          i.get("quantity"));
    event(shipment, "SHIPPED", carrier + "：" + tracking, "WAREHOUSE");
    db.update(
        "update shop_order set"
            + " status='SHIPPED',fulfillment_status='SHIPPED',tracking=?,version=version+1 where"
            + " id=?",
        carrier + "：" + tracking,
        id);
    db.audit(a.tenantId(), a.id(), "mall.order.shipped", id, Map.of("shipmentId", shipment));
    return db.one("select * from shipment where id=?", shipment);
  }

  @Transactional
  public void received(Actor a, String id) {
    MallRules.buyer(a);
    var o = identity.order(a, id, true);
    MallOrderService.local(o);
    if ("DELIVERED".equals(o.get("fulfillmentStatus"))) return;
    if (!"SHIPPED".equals(o.get("fulfillmentStatus"))) throw Problem.conflict("订单尚未发货");
    var s = db.one("select * from shipment where order_id=?", id);
    long now = Json.now();
    db.update("update shipment set status='DELIVERED',updated_at=? where id=?", now, s.get("id"));
    event(Db.text(s, "id"), "DELIVERED", "买家本人确认收货", "BUYER");
    db.update(
        "update shop_order set status=case when refunded_minor=paid_minor then 'REFUNDED' else"
            + " 'DELIVERED'"
            + " end,fulfillment_status='DELIVERED',signed_at=?,tracking=?,version=version+1 where"
            + " id=?",
        now,
        "买家已确认签收；" + o.get("tracking"),
        id);
    db.audit(a.tenantId(), a.id(), "mall.order.received", id, Map.of("source", "BUYER"));
  }

  private void event(String id, String type, String description, String source) {
    db.update(
        "insert into shipment_event(id,shipment_id,event_type,description,source,created_at)"
            + " values(?,?,?,?,?,?)",
        Json.id(),
        id,
        type,
        description,
        source,
        Json.now());
  }
}
