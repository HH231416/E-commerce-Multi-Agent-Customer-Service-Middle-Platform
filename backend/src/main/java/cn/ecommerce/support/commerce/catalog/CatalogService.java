package cn.ecommerce.support.commerce.catalog;

import cn.ecommerce.support.commerce.MallRules;
import cn.ecommerce.support.identity.Actor;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CatalogService {
  private final Db db;

  public CatalogService(Db db) {
    this.db = db;
  }

  public List<Map<String, Object>> list(Actor a) {
    var products =
        db.list(
            "select p.*,c.name as category_name from product p left join product_category c on"
                + " c.id=p.category_id where p.tenant_id=? and p.shop_id=?"
                + (a.admin() ? "" : " and p.status='ON_SALE'")
                + " order by p.id",
            a.tenantId(),
            a.shopId());
    products.forEach(
        p ->
            p.put(
                "skus",
                db.list(
                    "select s.*,i.on_hand,i.reserved,(i.on_hand-i.reserved) as available from"
                        + " product_sku s join inventory_stock i on i.sku_id=s.id where"
                        + " s.product_id=?"
                        + (a.admin() ? "" : " and s.status='ON_SALE'")
                        + " order by s.id",
                    p.get("id"))));
    return products;
  }

  public List<Map<String, Object>> categories(Actor a) {
    return db.list(
        "select * from product_category where tenant_id=? and shop_id=? order by name",
        a.tenantId(),
        a.shopId());
  }

  @Transactional
  public Map<String, Object> category(Actor a, String name) {
    MallRules.admin(a);
    name = MallRules.text(name, 100, "分类名称");
    db.one("select id from shop where id=? and tenant_id=? for update", a.shopId(), a.tenantId());
    var old =
        db.optional(
            "select * from product_category where tenant_id=? and shop_id=? and name=?",
            a.tenantId(),
            a.shopId(),
            name);
    if (old.isPresent()) return old.get();
    String id = Json.id();
    db.update(
        "insert into product_category(id,tenant_id,shop_id,name) values(?,?,?,?)",
        id,
        a.tenantId(),
        a.shopId(),
        name);
    return db.one("select * from product_category where id=?", id);
  }

  public record SkuInput(String code, String specifications, long priceMinor, int stock) {}

  public record ProductInput(
      String name, String description, String categoryId, List<SkuInput> skus) {}

  @Transactional
  public Map<String, Object> create(Actor a, ProductInput input) {
    MallRules.admin(a);
    String name = MallRules.text(input.name(), 200, "商品名称");
    String description = MallRules.text(input.description(), 10000, "商品描述");
    if (input.skus() == null || input.skus().isEmpty() || input.skus().size() > 30)
      throw Problem.bad("每个商品需要1—30个SKU");
    if (input.categoryId() != null && !input.categoryId().isBlank())
      db.one(
          "select id from product_category where id=? and tenant_id=? and shop_id=?",
          input.categoryId(),
          a.tenantId(),
          a.shopId());
    Set<String> codes = new HashSet<>();
    for (var s : input.skus()) {
      if (s == null) throw Problem.bad("SKU不能为空");
      String code = MallRules.text(s.code(), 100, "SKU编码");
      if (!codes.add(code)) throw Problem.bad("SKU编码重复");
      MallRules.text(s.specifications(), 1000, "规格");
      MallRules.money(s.priceMinor());
      if (s.priceMinor() == 0 || s.stock() < 0 || s.stock() > 1_000_000)
        throw Problem.bad("价格必须大于零，库存须在0—100万之间");
      if (db.count(
              "select count(*) from product_sku where tenant_id=? and shop_id=? and code=?",
              a.tenantId(),
              a.shopId(),
              code)
          > 0) throw Problem.conflict("SKU编码已存在");
    }
    String id = Json.id();
    db.update(
        "insert into product(id,tenant_id,shop_id,name,description,price_minor,stock,category_id)"
            + " values(?,?,?,?,?,?,?,?)",
        id,
        a.tenantId(),
        a.shopId(),
        name,
        description,
        input.skus().stream().mapToLong(SkuInput::priceMinor).min().orElseThrow(),
        input.skus().stream().mapToInt(SkuInput::stock).sum(),
        input.categoryId() == null || input.categoryId().isBlank() ? null : input.categoryId());
    for (var s : input.skus()) {
      String sku = Json.id();
      db.update(
          "insert into product_sku(id,product_id,tenant_id,shop_id,code,specifications,price_minor)"
              + " values(?,?,?,?,?,?,?)",
          sku,
          id,
          a.tenantId(),
          a.shopId(),
          s.code().strip(),
          s.specifications().strip(),
          s.priceMinor());
      db.update("insert into inventory_stock(sku_id,on_hand) values(?,?)", sku, s.stock());
      db.update(
          "insert into"
              + " inventory_ledger(id,sku_id,business_key,operation,quantity,on_hand,reserved,actor_id,created_at)"
              + " values(?,?,?,'INITIAL',?,?,0,?,?)",
          Json.id(),
          sku,
          "create",
          s.stock(),
          s.stock(),
          a.id(),
          Json.now());
    }
    db.audit(a.tenantId(), a.id(), "catalog.created", id, Map.of("name", name));
    return db.one("select * from product where id=?", id);
  }

  @Transactional
  public void updateSku(Actor a, String id, long price, String status, int version) {
    MallRules.admin(a);
    MallRules.money(price);
    if (price == 0 || !Set.of("ON_SALE", "OFF_SALE").contains(status))
      throw Problem.bad("价格或销售状态无效");
    var sku =
        db.one(
            "select * from product_sku where id=? and tenant_id=? and shop_id=? for update",
            id,
            a.tenantId(),
            a.shopId());
    if (Db.number(sku, "version") != version) throw Problem.conflict("SKU版本已变更，请刷新");
    db.update(
        "update product_sku set price_minor=?,status=?,version=version+1 where id=?",
        price,
        status,
        id);
    db.update(
        "update product set price_minor=(select min(price_minor) from product_sku where"
            + " product_id=?),version=version+1 where id=?",
        sku.get("productId"),
        sku.get("productId"));
    db.audit(
        a.tenantId(),
        a.id(),
        "catalog.sku.updated",
        id,
        Map.of("priceMinor", price, "status", status));
  }

  @Transactional
  public void status(Actor a, String id, String status, int version) {
    MallRules.admin(a);
    if (!Set.of("ON_SALE", "OFF_SALE").contains(status)) throw Problem.bad("销售状态无效");
    if (db.update(
            "update product set status=?,version=version+1 where id=? and tenant_id=? and shop_id=?"
                + " and version=?",
            status,
            id,
            a.tenantId(),
            a.shopId(),
            version)
        != 1) throw Problem.conflict("商品不存在或版本已变更");
    db.audit(a.tenantId(), a.id(), "catalog.status", id, Map.of("status", status));
  }
}
