package cn.ecommerce.support.commerce.cart;

import cn.ecommerce.support.commerce.MallRules;
import cn.ecommerce.support.identity.Actor;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CartService {
  private final Db db;

  public CartService(Db db) {
    this.db = db;
  }

  public List<Map<String, Object>> list(Actor a) {
    MallRules.buyer(a);
    return db.list(
        "select c.*,s.code,s.specifications,s.price_minor,s.status as sku_status,p.name,p.status as"
            + " product_status,(i.on_hand-i.reserved) as available from cart_item c join"
            + " product_sku s on s.id=c.sku_id join product p on p.id=s.product_id join"
            + " inventory_stock i on i.sku_id=s.id where c.tenant_id=? and c.shop_id=? and"
            + " c.customer_id=? order by c.updated_at desc,c.id",
        a.tenantId(),
        a.shopId(),
        a.id());
  }

  @Transactional
  public void set(Actor a, String sku, int q) {
    MallRules.buyer(a);
    if (q < 0 || q > 99) throw Problem.bad("购物车数量须为0—99");
    db.one("select id from account where id=? for update", a.id());
    db.one(
        "select id from product_sku where id=? and tenant_id=? and shop_id=?",
        sku,
        a.tenantId(),
        a.shopId());
    if (q == 0) {
      db.update(
          "delete from cart_item where tenant_id=? and shop_id=? and customer_id=? and sku_id=?",
          a.tenantId(),
          a.shopId(),
          a.id(),
          sku);
      return;
    }
    if (db.update(
            "update cart_item set quantity=?,updated_at=? where tenant_id=? and shop_id=? and"
                + " customer_id=? and sku_id=?",
            q,
            Json.now(),
            a.tenantId(),
            a.shopId(),
            a.id(),
            sku)
        == 0)
      db.update(
          "insert into cart_item(id,tenant_id,shop_id,customer_id,sku_id,quantity,updated_at)"
              + " values(?,?,?,?,?,?,?)",
          Json.id(),
          a.tenantId(),
          a.shopId(),
          a.id(),
          sku,
          q,
          Json.now());
  }
}
