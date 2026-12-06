package cn.ecommerce.support.commerce.order;

import cn.ecommerce.support.commerce.MallRules;
import cn.ecommerce.support.commerce.checkout.CheckoutService;
import cn.ecommerce.support.commerce.inventory.InventoryService;
import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.integration.CommerceConnector;
import cn.ecommerce.support.shared.*;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MallOrderService {
  private final Db db;
  private final IdentityService identity;
  private final CheckoutService checkout;
  private final InventoryService inventory;
  private final CommerceConnector connector;

  public MallOrderService(
      Db db,
      IdentityService identity,
      CheckoutService checkout,
      InventoryService inventory,
      CommerceConnector connector) {
    this.db = db;
    this.identity = identity;
    this.checkout = checkout;
    this.inventory = inventory;
    this.connector = connector;
  }

  @Transactional
  @SuppressWarnings("unchecked")
  public Map<String, Object> create(Actor a, String quoteId, String key) {
    MallRules.buyer(a);
    MallRules.text(key, 100, "下单请求键");
    if (connector.remote()) throw Problem.conflict("当前店铺由外部商城管理，不能同时创建本地权威订单");
    db.one("select id from account where id=? for update", a.id());
    var old =
        db.optional(
            "select * from shop_order where tenant_id=? and shop_id=? and customer_id=? and"
                + " request_key=?",
            a.tenantId(),
            a.shopId(),
            a.id(),
            key);
    if (old.isPresent()) {
      if (!quoteId.equals(old.get().get("quoteId"))) throw Problem.conflict("同一请求键不能更换报价");
      return detail(a, Db.text(old.get(), "id"));
    }
    var q = checkout.get(a, quoteId);
    if (Db.number(q, "expiresAt") <= Json.now()) throw Problem.conflict("报价已过期，请重新结算");
    if (Db.number(q, "policyVersion") != Db.number(checkout.policy(a), "version"))
      throw Problem.conflict("计价规则已更新，请重新结算");
    List<Map<String, Object>> items = (List<Map<String, Object>>) q.get("items");
    // 价格锁与后台SKU改价互斥；再按固定顺序锁商品，避免上下架穿越校验。
    for (var i : items) {
      var sku =
          db.one(
              "select * from product_sku where id=? and tenant_id=? and shop_id=? for update",
              i.get("skuId"),
              a.tenantId(),
              a.shopId());
      if (!sku.get("status").equals("ON_SALE")
          || Db.number(sku, "version") != Db.number(i, "skuVersion"))
        throw Problem.conflict("规格价格或状态已变更，请重新结算");
    }
    for (var i : items)
      db.one("select * from inventory_stock where sku_id=? for update", i.get("skuId"));
    for (String product :
        items.stream().map(i -> Db.text(i, "productId")).distinct().sorted().toList()) {
      var p = db.one("select * from product where id=? for update", product);
      if (!p.get("status").equals("ON_SALE")
          || items.stream()
              .filter(i -> product.equals(i.get("productId")))
              .anyMatch(i -> Db.number(i, "productVersion") != Db.number(p, "version")))
        throw Problem.conflict("商品已变更，请重新结算");
    }
    String id = "EC" + Json.now() + ThreadLocalRandom.current().nextInt(100000, 999999);
    long now = Json.now();
    db.update(
        "insert into"
            + " shop_order(id,tenant_id,shop_id,customer_id,product_id,status,paid_minor,tracking,created_at,source_system,quote_id,request_key,request_hash,total_minor,goods_minor,discount_minor,shipping_minor,address_json,payment_status,fulfillment_status,expires_at)"
            + " values(?,?,?,?,?,'PENDING_PAYMENT',0,'等待付款',?,'LOCAL_MALL',?,?,?,?,?,?,?,?,'UNPAID','UNFULFILLED',?)",
        id,
        a.tenantId(),
        a.shopId(),
        a.id(),
        items.getFirst().get("productId"),
        now,
        quoteId,
        key,
        quoteId,
        q.get("totalMinor"),
        q.get("goodsMinor"),
        q.get("discountMinor"),
        q.get("shippingMinor"),
        Json.write(q.get("address")),
        now + 1_800_000);
    int n = 0;
    for (var i : items)
      db.update(
          "insert into"
              + " order_item(id,order_id,product_id,quantity,paid_minor,sku_id,product_name,specifications,unit_price_minor,discount_minor,shipping_minor)"
              + " values(?,?,?,?,?,?,?,?,?,?,?)",
          id + "-" + (++n),
          id,
          i.get("productId"),
          i.get("quantity"),
          i.get("paidMinor"),
          i.get("skuId"),
          i.get("productName"),
          i.get("specifications"),
          i.get("unitPriceMinor"),
          i.get("discountMinor"),
          i.get("shippingMinor"));
    inventory.reserve(id, items, a.id());
    for (var i : items)
      db.update(
          "delete from cart_item where customer_id=? and tenant_id=? and shop_id=? and sku_id=? and"
              + " quantity=?",
          a.id(),
          a.tenantId(),
          a.shopId(),
          i.get("skuId"),
          i.get("quantity"));
    db.audit(
        a.tenantId(),
        a.id(),
        "mall.order.created",
        id,
        Map.of("quoteId", quoteId, "totalMinor", q.get("totalMinor")));
    return detail(a, id);
  }

  public List<Map<String, Object>> list(Actor a) {
    return db.list(
        "select"
            + " o.id,o.status,o.total_minor,o.paid_minor,o.refunded_minor,o.payment_status,o.fulfillment_status,o.refund_status,o.currency,o.tracking,o.created_at,o.expires_at,o.customer_id"
            + " from shop_order o where o.tenant_id=? and o.shop_id=? and"
            + " o.source_system='LOCAL_MALL'"
            + (a.staff() ? "" : " and o.customer_id=?")
            + " order by o.created_at desc,o.id limit 200",
        a.staff()
            ? new Object[] {a.tenantId(), a.shopId()}
            : new Object[] {a.tenantId(), a.shopId(), a.id()});
  }

  public Map<String, Object> detail(Actor a, String id) {
    var o = identity.order(a, id, false);
    local(o);
    o.put("items", db.list("select * from order_item where order_id=? order by id", id));
    // 地址只在商城买家本人或履约管理员界面返回；Agent查询门面另行脱敏。
    if (!a.staff() || a.admin()) o.put("address", Json.map(o.get("addressJson")));
    o.remove("addressJson");
    o.remove("requestHash");
    o.remove("requestKey");
    o.put(
        "payment",
        db.optional(
                "select id,provider,status,amount_minor,currency,checkout_url,refunded_minor,error"
                    + " from payment_order where order_id=?",
                id)
            .orElse(null));
    var shipment = db.optional("select * from shipment where order_id=?", id);
    shipment.ifPresent(
        s ->
            s.put(
                "events",
                db.list(
                    "select * from shipment_event where shipment_id=? order by created_at,id",
                    s.get("id"))));
    o.put("shipment", shipment.orElse(null));
    return o;
  }

  @Transactional
  public Map<String, Object> cancel(Actor a, String id) {
    MallRules.buyer(a);
    var o = identity.order(a, id, true);
    local(o);
    if (o.get("status").equals("CANCELLED") && Db.number(o, "paidMinor") == 0) return detail(a, id);
    if (!o.get("status").equals("PENDING_PAYMENT")) throw Problem.conflict("已付款订单请通过售后申请取消");
    var p = db.optional("select * from payment_order where order_id=?", id);
    if (p.isPresent() && !Set.of("CREATED", "CLOSED").contains(p.get().get("status")))
      throw Problem.conflict("支付渠道已受理或结果未知，请先查询并关闭支付单");
    closeUnpaid(o, a.id());
    return detail(a, id);
  }

  public void closeUnpaid(Map<String, Object> o, String actor) {
    if (!o.get("status").equals("PENDING_PAYMENT")) return;
    db.update(
        "update payment_order set status='CLOSED',updated_at=? where order_id=? and"
            + " status='CREATED'",
        Json.now(),
        o.get("id"));
    inventory.finish(Db.text(o, "id"), false, actor);
    db.update(
        "update shop_order set"
            + " status='CANCELLED',payment_status='CLOSED',version=version+1,tracking='未付款订单已关闭'"
            + " where id=?",
        o.get("id"));
    db.audit(Db.text(o, "tenantId"), actor, "mall.order.closed", Db.text(o, "id"), Map.of());
  }

  public static void local(Map<String, Object> o) {
    if (!"LOCAL_MALL".equals(o.get("sourceSystem"))) throw Problem.conflict("该订单不属于本地商城交易域");
  }
}
