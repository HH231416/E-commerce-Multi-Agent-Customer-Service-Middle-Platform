package cn.ecommerce.support.commerce.inventory;

import cn.ecommerce.support.commerce.MallRules;
import cn.ecommerce.support.identity.Actor;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InventoryService {
  private final Db db;

  public InventoryService(Db db) {
    this.db = db;
  }

  @Transactional
  public void adjust(Actor a, String sku, int delta, String key) {
    MallRules.admin(a);
    MallRules.text(key, 100, "库存请求键");
    if (delta == 0 || Math.abs((long) delta) > 1_000_000) throw Problem.bad("调整数量无效");
    db.one(
        "select id from product_sku where id=? and tenant_id=? and shop_id=?",
        sku,
        a.tenantId(),
        a.shopId());
    db.one("select * from inventory_stock where sku_id=? for update", sku);
    var old =
        db.optional(
            "select * from inventory_ledger where sku_id=? and business_key=? and"
                + " operation='ADJUST'",
            sku,
            key);
    if (old.isPresent()) {
      if (Db.number(old.get(), "quantity") != delta) throw Problem.conflict("同一请求键不能改变库存调整数");
      return;
    }
    if (db.update(
            "update inventory_stock set on_hand=on_hand+?,version=version+1 where sku_id=? and"
                + " on_hand+? >= reserved and on_hand+? <= 1000000",
            delta,
            sku,
            delta,
            delta)
        != 1) throw Problem.conflict("调整后库存不能小于占用库存或超过上限");
    ledger(sku, key, "ADJUST", delta, a.id());
    sync(sku);
  }

  // 调用方先持有订单锁；多SKU按固定顺序加锁，事务外部不暴露此接口。
  public void reserve(String order, List<Map<String, Object>> items, String actor) {
    for (var item :
        items.stream().sorted(Comparator.comparing(i -> Db.text(i, "skuId"))).toList()) {
      String sku = Db.text(item, "skuId");
      int q = (int) Db.number(item, "quantity");
      db.one("select * from inventory_stock where sku_id=? for update", sku);
      if (db.update(
              "update inventory_stock set reserved=reserved+?,version=version+1 where sku_id=? and"
                  + " on_hand-reserved>=?",
              q,
              sku,
              q)
          != 1) throw Problem.conflict("库存不足，请重新结算");
      db.update(
          "insert into inventory_reservation(order_id,sku_id,quantity,status) values(?,?,?,'HELD')",
          order,
          sku,
          q);
      ledger(sku, order, "RESERVE", q, actor);
      sync(sku);
    }
  }

  public void finish(String order, boolean consume, String actor) {
    for (var r :
        db.list("select * from inventory_reservation where order_id=? order by sku_id", order)) {
      String sku = Db.text(r, "skuId");
      db.one("select * from inventory_stock where sku_id=? for update", sku);
      if (!r.get("status").equals("HELD")) continue;
      int q = (int) Db.number(r, "quantity");
      db.update(
          "update inventory_stock set reserved=reserved-?,on_hand=on_hand-?,version=version+1 where"
              + " sku_id=?",
          q,
          consume ? q : 0,
          sku);
      db.update(
          "update inventory_reservation set status=? where order_id=? and sku_id=?",
          consume ? "CONSUMED" : "RELEASED",
          order,
          sku);
      ledger(sku, order, consume ? "CONSUME" : "RELEASE", q, actor);
      sync(sku);
    }
  }

  public void replacement(String sku, int q, String business, String actor) {
    db.one("select * from inventory_stock where sku_id=? for update", sku);
    if (db.count(
            "select count(*) from inventory_ledger where sku_id=? and business_key=? and"
                + " operation='REPLACEMENT'",
            sku,
            business)
        > 0) return;
    if (db.update(
            "update inventory_stock set on_hand=on_hand-?,version=version+1 where sku_id=? and"
                + " on_hand-reserved>=?",
            q,
            sku,
            q)
        != 1) throw Problem.conflict("换补可用库存不足");
    ledger(sku, business, "REPLACEMENT", q, actor);
    sync(sku);
  }

  public List<Map<String, Object>> ledger(Actor a) {
    MallRules.admin(a);
    return db.list(
        "select l.*,s.code from inventory_ledger l join product_sku s on s.id=l.sku_id where"
            + " s.tenant_id=? and s.shop_id=? order by l.created_at desc,l.id limit 300",
        a.tenantId(),
        a.shopId());
  }

  private void ledger(String sku, String business, String operation, int q, String actor) {
    var stock = db.one("select * from inventory_stock where sku_id=?", sku);
    db.update(
        "insert into"
            + " inventory_ledger(id,sku_id,business_key,operation,quantity,on_hand,reserved,actor_id,created_at)"
            + " values(?,?,?,?,?,?,?,?,?)",
        Json.id(),
        sku,
        business,
        operation,
        q,
        stock.get("onHand"),
        stock.get("reserved"),
        actor,
        Json.now());
  }

  private void sync(String sku) {
    var s = db.one("select product_id from product_sku where id=?", sku);
    db.update(
        "update product set stock=(select coalesce(sum(i.on_hand-i.reserved),0) from"
            + " inventory_stock i join product_sku s on s.id=i.sku_id where s.product_id=?) where"
            + " id=?",
        s.get("productId"),
        s.get("productId"));
  }
}
