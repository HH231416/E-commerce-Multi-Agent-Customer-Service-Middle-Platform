package cn.ecommerce.support.integration;

import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 仅保存授权远程快照，交易授权与资金事实仍由 OMS 拥有。 */
@Service
public class OrderProjection {
  private final Db db;

  public OrderProjection(Db db) {
    this.db = db;
  }

  @Transactional
  public void sync(Actor a, Map<String, Object> remote) {
    if (!a.tenantId().equals(remote.get("tenantId"))
        || !a.shopId().equals(remote.get("shopId"))
        || (!a.staff() && !a.id().equals(remote.get("customerId")))) throw Problem.missing();
    String id = required(remote, "id"),
        product = required(remote, "productId"),
        customer = required(remote, "customerId");
    if (db.count("select count(*) from account where id=? and tenant_id=?", customer, a.tenantId())
        != 1) throw Problem.conflict("远程买家身份尚未与本地可信身份绑定");
    long paid = CommerceConnector.integer(remote, "paidMinor"),
        refunded = CommerceConnector.integer(remote, "refundedMinor"),
        version = CommerceConnector.integer(remote, "version");
    if (paid < 0 || refunded < 0 || refunded > paid || version < 1)
      throw Problem.bad("远程订单金额或版本不合法");
    ensureProduct(a, product, Objects.toString(remote.get("productName"), product), paid);
    var existing = db.optional("select * from shop_order where id=? for update", id);
    if (existing.isEmpty())
      db.update(
          "insert into"
              + " shop_order(id,tenant_id,shop_id,customer_id,product_id,status,paid_minor,refunded_minor,currency,tracking,signed_at,version,created_at)"
              + " values(?,?,?,?,?,?,?,?,?,?,?,?,?)",
          id,
          a.tenantId(),
          a.shopId(),
          customer,
          product,
          required(remote, "status"),
          paid,
          refunded,
          required(remote, "currency"),
          Objects.toString(remote.get("tracking"), ""),
          remote.get("signedAt"),
          version,
          Json.now());
    else {
      var o = existing.get();
      if ("LOCAL_MALL".equals(o.get("sourceSystem"))) throw Problem.conflict("外部订单不能覆盖本地商城权威订单");
      if (!a.tenantId().equals(o.get("tenantId"))
          || !a.shopId().equals(o.get("shopId"))
          || !customer.equals(o.get("customerId"))) throw Problem.missing();
      if (Db.number(o, "reservedMinor") > 0
          || db.count(
                  "select count(*) from aftersale_case where order_id=? and status not in"
                      + " ('COMPLETED','REJECTED','FAILED')",
                  id)
              > 0) return;
      db.update(
          "update shop_order set"
              + " status=?,paid_minor=?,refunded_minor=?,currency=?,tracking=?,signed_at=?,version=?"
              + " where id=?",
          required(remote, "status"),
          paid,
          refunded,
          required(remote, "currency"),
          Objects.toString(remote.get("tracking"), ""),
          remote.get("signedAt"),
          version,
          id);
    }
    db.update(
        "update shop_order set"
            + " source_system='REMOTE',external_order_id=?,total_minor=paid_minor,goods_minor=paid_minor"
            + " where id=?",
        id,
        id);
    if (!(remote.get("items") instanceof List<?> items) || items.isEmpty() || items.size() > 100)
      throw Problem.bad("远程订单缺少订单项或数量过大");
    Set<String> seen = new HashSet<>();
    long total = 0, refundTotal = 0;
    for (Object object : items) {
      if (!(object instanceof Map<?, ?> raw)) throw Problem.bad("订单项格式无效");
      Map<String, Object> item = new HashMap<>();
      raw.forEach((k, v) -> item.put(k.toString(), v));
      String itemId = required(item, "id"), pid = required(item, "productId");
      long quantity = CommerceConnector.integer(item, "quantity"),
          value = CommerceConnector.integer(item, "paidMinor"),
          itemRefund = CommerceConnector.integer(item, "refundedMinor"),
          serviced = CommerceConnector.integer(item, "servicedQuantity");
      if (!seen.add(itemId)
          || quantity < 1
          || quantity > 100000
          || value < 0
          || itemRefund < 0
          || itemRefund > value
          || serviced < 0
          || serviced > quantity) throw Problem.bad("订单项金额数量无效");
      total = Math.addExact(total, value);
      refundTotal = Math.addExact(refundTotal, itemRefund);
      ensureProduct(a, pid, pid, value);
      var old = db.optional("select * from order_item where id=?", itemId);
      if (old.isEmpty())
        db.update(
            "insert into"
                + " order_item(id,order_id,product_id,quantity,paid_minor,refunded_minor,serviced_quantity)"
                + " values(?,?,?,?,?,?,?)",
            itemId,
            id,
            pid,
            quantity,
            value,
            itemRefund,
            serviced);
      else {
        if (!id.equals(old.get().get("orderId"))
            || !pid.equals(old.get().get("productId"))
            || Db.number(old.get(), "quantity") != quantity
            || Db.number(old.get(), "paidMinor") != value
            || Db.number(old.get(), "refundedMinor") > itemRefund
            || Db.number(old.get(), "servicedQuantity") > serviced)
          throw Problem.conflict("订单项快照冲突或交易系统快照落后");
        db.update(
            "update order_item set refunded_minor=?,serviced_quantity=? where id=?",
            itemRefund,
            serviced,
            itemId);
      }
    }
    if (total != paid
        || refundTotal != refunded
        || db.count("select count(*) from order_item where order_id=?", id) != seen.size())
      throw Problem.conflict("订单与订单项金额或数量不一致");
  }

  private void ensureProduct(Actor a, String id, String name, long paid) {
    var old = db.optional("select * from product where id=?", id);
    if (old.isEmpty())
      db.update(
          "insert into product(id,tenant_id,shop_id,name,description,price_minor,stock)"
              + " values(?,?,?,?,?,?,0)",
          id,
          a.tenantId(),
          a.shopId(),
          name,
          "远程商品投影",
          paid);
    else if (!a.tenantId().equals(old.get().get("tenantId"))
        || !a.shopId().equals(old.get().get("shopId"))) throw Problem.missing();
  }

  private String required(Map<String, Object> row, String key) {
    String value = Db.text(row, key);
    if (value.isBlank() || value.length() > 100) throw Problem.bad("远程响应缺少字段 " + key);
    return value;
  }
}
