package cn.ecommerce.support.commerce.checkout;

import cn.ecommerce.support.commerce.MallRules;
import cn.ecommerce.support.commerce.customer.AddressService;
import cn.ecommerce.support.identity.Actor;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CheckoutService {
  private final Db db;
  private final AddressService addresses;

  public CheckoutService(Db db, AddressService addresses) {
    this.db = db;
    this.addresses = addresses;
  }

  public record Line(String skuId, int quantity) {}

  public record Input(String addressId, List<Line> items) {}

  @Transactional
  public Map<String, Object> quote(Actor a, Input input) {
    MallRules.buyer(a);
    if (input.items() == null || input.items().isEmpty() || input.items().size() > 30)
      throw Problem.bad("请选择1—30项商品");
    if (input.items().stream().anyMatch(i -> i == null || i.skuId() == null || i.skuId().isBlank()))
      throw Problem.bad("商品SKU不能为空");
    var address = addresses.get(a, input.addressId());
    var snapshot = new LinkedHashMap<String, Object>();
    for (String key : List.of("recipient", "phone", "region", "street"))
      snapshot.put(key, address.get(key));
    List<Map<String, Object>> items = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    long goods = 0;
    for (var line : input.items().stream().sorted(Comparator.comparing(Line::skuId)).toList()) {
      MallRules.quantity(line.quantity());
      if (!seen.add(line.skuId())) throw Problem.bad("同一SKU不能重复提交");
      var sku =
          db.one(
              "select s.*,p.name,p.status as product_status,p.version as"
                  + " product_version,(i.on_hand-i.reserved) as available from product_sku s join"
                  + " product p on p.id=s.product_id join inventory_stock i on i.sku_id=s.id where"
                  + " s.id=? and s.tenant_id=? and s.shop_id=?",
              line.skuId(),
              a.tenantId(),
              a.shopId());
      if (!sku.get("status").equals("ON_SALE") || !sku.get("productStatus").equals("ON_SALE"))
        throw Problem.conflict("商品已下架");
      if (Db.number(sku, "available") < line.quantity()) throw Problem.conflict("商品库存不足");
      long amount = Math.multiplyExact(Db.number(sku, "priceMinor"), line.quantity());
      goods = Math.addExact(goods, amount);
      var item = new LinkedHashMap<String, Object>();
      item.put("skuId", line.skuId());
      item.put("productId", sku.get("productId"));
      item.put("productName", sku.get("name"));
      item.put("specifications", sku.get("specifications"));
      item.put("unitPriceMinor", sku.get("priceMinor"));
      item.put("quantity", line.quantity());
      item.put("skuVersion", sku.get("version"));
      item.put("productVersion", sku.get("productVersion"));
      item.put("goodsMinor", amount);
      items.add(item);
    }
    var policy = policy(a);
    long discount =
        Db.number(policy, "discountThreshold") > 0
                && goods >= Db.number(policy, "discountThreshold")
            ? Math.min(Db.number(policy, "discountMinor"), goods - 1)
            : 0;
    long shipping =
        Db.number(policy, "freeShippingThreshold") > 0
                && goods >= Db.number(policy, "freeShippingThreshold")
            ? 0
            : Db.number(policy, "shippingMinor");
    // 累计整数比例分摊，最后一项吸收余数；保证订单项之和严格等于实付。
    long accumulated = 0, lastDiscount = 0, lastShipping = 0;
    for (var item : items) {
      accumulated += Db.number(item, "goodsMinor");
      long d = allocate(discount, accumulated, goods), sh = allocate(shipping, accumulated, goods);
      item.put("discountMinor", d - lastDiscount);
      item.put("shippingMinor", sh - lastShipping);
      item.put(
          "paidMinor", Db.number(item, "goodsMinor") - (d - lastDiscount) + (sh - lastShipping));
      lastDiscount = d;
      lastShipping = sh;
    }
    String id = Json.id();
    long now = Json.now();
    db.update(
        "insert into"
            + " checkout_quote(id,tenant_id,shop_id,customer_id,address_json,items_json,goods_minor,discount_minor,shipping_minor,total_minor,policy_version,expires_at,created_at)"
            + " values(?,?,?,?,?,?,?,?,?,?,?,?,?)",
        id,
        a.tenantId(),
        a.shopId(),
        a.id(),
        Json.write(snapshot),
        Json.write(items),
        goods,
        discount,
        shipping,
        goods - discount + shipping,
        policy.get("version"),
        now + 600_000,
        now);
    return get(a, id);
  }

  private static long allocate(long amount, long accumulated, long total) {
    return java.math.BigInteger.valueOf(amount)
        .multiply(java.math.BigInteger.valueOf(accumulated))
        .divide(java.math.BigInteger.valueOf(total))
        .longValueExact();
  }

  public Map<String, Object> get(Actor a, String id) {
    var q =
        db.one(
            "select * from checkout_quote where id=? and tenant_id=? and shop_id=? and"
                + " customer_id=?",
            id,
            a.tenantId(),
            a.shopId(),
            a.id());
    q.put("items", Json.read(Db.text(q, "itemsJson"), List.class));
    q.put("address", Json.map(q.get("addressJson")));
    q.remove("itemsJson");
    q.remove("addressJson");
    return q;
  }

  public Map<String, Object> policy(Actor a) {
    return db.optional("select * from commerce_policy where shop_id=?", a.shopId())
        .orElseGet(
            () ->
                new LinkedHashMap<>(
                    Map.of(
                        "shippingMinor",
                        0L,
                        "freeShippingThreshold",
                        0L,
                        "discountThreshold",
                        0L,
                        "discountMinor",
                        0L,
                        "version",
                        0)));
  }

  public record PolicyInput(
      long shippingMinor,
      long freeShippingThreshold,
      long discountThreshold,
      long discountMinor,
      int version) {}

  @Transactional
  public Map<String, Object> savePolicy(Actor a, PolicyInput input) {
    MallRules.admin(a);
    for (long v :
        List.of(
            input.shippingMinor(),
            input.freeShippingThreshold(),
            input.discountThreshold(),
            input.discountMinor())) MallRules.money(v);
    if (input.discountMinor() > input.discountThreshold()) throw Problem.bad("满减金额不能超过门槛");
    db.one("select id from shop where id=? and tenant_id=? for update", a.shopId(), a.tenantId());
    var old = policy(a);
    if (Db.number(old, "version") != input.version()) throw Problem.conflict("计价规则已变更，请刷新");
    if (input.version() == 0)
      db.update(
          "insert into"
              + " commerce_policy(shop_id,shipping_minor,free_shipping_threshold,discount_threshold,discount_minor)"
              + " values(?,?,?,?,?)",
          a.shopId(),
          input.shippingMinor(),
          input.freeShippingThreshold(),
          input.discountThreshold(),
          input.discountMinor());
    else
      db.update(
          "update commerce_policy set"
              + " shipping_minor=?,free_shipping_threshold=?,discount_threshold=?,discount_minor=?,version=version+1"
              + " where shop_id=?",
          input.shippingMinor(),
          input.freeShippingThreshold(),
          input.discountThreshold(),
          input.discountMinor(),
          a.shopId());
    db.audit(a.tenantId(), a.id(), "commerce.policy", a.shopId(), input);
    return policy(a);
  }
}
