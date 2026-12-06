package cn.ecommerce.support.integration;

import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;

@Service
public class CommerceService {
  private final Db db;
  private final IdentityService identity;
  private final CommerceConnector connector;

  public CommerceService(Db db, IdentityService identity, CommerceConnector connector) {
    this.db = db;
    this.connector = connector;
    this.identity = identity;
  }

  @SuppressWarnings("unchecked")
  public List<Map<String, Object>> products(Actor a) {
    if (connector.remote()) return remoteList(a, "/products", false);
    return db.list(
        "select * from product where tenant_id=? and shop_id=? order by id",
        a.tenantId(),
        a.shopId());
  }

  @SuppressWarnings("unchecked")
  public List<Map<String, Object>> orders(Actor a) {
    var rows =
        db.list(
            "select o.*,p.name as product_name from shop_order o join product p on"
                + " p.id=o.product_id where o.tenant_id=? and o.shop_id=?"
                + (connector.remote() ? " and o.source_system='LOCAL_MALL'" : "")
                + (a.staff() ? "" : " and o.customer_id=?")
                + " order by o.created_at desc,o.id",
            a.staff()
                ? new Object[] {a.tenantId(), a.shopId()}
                : new Object[] {a.tenantId(), a.shopId(), a.id()});
    rows.forEach(this::redact);
    if (connector.remote()) {
      var external = remoteList(a, "/orders", true);
      for (var o : external) {
        if (db.count(
                "select count(*) from shop_order where id=? and source_system='LOCAL_MALL'",
                o.get("id"))
            > 0) throw Problem.conflict("外部订单号与本地商城订单号冲突");
        redact(o);
        rows.add(o);
      }
    }
    return rows;
  }

  public Map<String, Object> order(Actor a, String id) {
    if (connector.remote() && !localMall(id)) {
      var order = connector.get(a, "/orders/" + CommerceConnector.encode(id));
      if (!id.equals(order.get("id"))
          || !a.tenantId().equals(order.get("tenantId"))
          || !a.shopId().equals(order.get("shopId"))
          || (!a.staff() && !a.id().equals(order.get("customerId")))) throw Problem.missing();
      redact(order);
      return order;
    }
    var order = identity.order(a, id, false);
    redact(order);
    order.put("items", db.list("select * from order_item where order_id=?", id));
    return order;
  }

  private void redact(Map<String, Object> order) {
    order.remove("addressJson");
    order.remove("requestKey");
    order.remove("requestHash");
    order.remove("address");
    order.remove("payment");
  }

  private boolean localMall(String id) {
    return db.count("select count(*) from shop_order where id=? and source_system='LOCAL_MALL'", id)
        > 0;
  }

  public Map<String, Object> logistics(Actor a, String id) {
    var order = order(a, id);
    if (connector.remote() && !localMall(id)) {
      var result = connector.get(a, "/orders/" + CommerceConnector.encode(id) + "/logistics");
      if (!id.equals(result.get("orderId"))
          || !a.tenantId().equals(result.get("tenantId"))
          || !a.shopId().equals(result.get("shopId"))
          || !Objects.equals(order.get("customerId"), result.get("customerId")))
        throw Problem.missing();
      return result;
    }
    return Map.of(
        "orderId",
        id,
        "status",
        order.get("status"),
        "summary",
        Objects.toString(order.get("tracking"), "暂无物流"),
        "deliveries",
        db.list(
            "select d.status,d.carrier,d.tracking_no,d.updated_at from replacement_delivery d join"
                + " aftersale_case c on c.id=d.case_id where c.order_id=?",
            id),
        "source",
        "LOCAL");
  }

  private List<Map<String, Object>> remoteList(Actor a, String path, boolean orders) {
    Object raw = connector.get(a, path).get("items");
    if (!(raw instanceof List<?> list) || list.size() > 1000)
      throw new Problem(502, "invalid_commerce_response", "交易列表格式无效");
    List<Map<String, Object>> rows = new ArrayList<>();
    for (Object item : list) {
      if (!(item instanceof Map<?, ?> map))
        throw new Problem(502, "invalid_commerce_response", "交易列表项格式无效");
      Map<String, Object> row = new HashMap<>();
      map.forEach((k, v) -> row.put(k.toString(), v));
      if (!a.tenantId().equals(row.get("tenantId"))
          || !a.shopId().equals(row.get("shopId"))
          || (orders && !a.staff() && !a.id().equals(row.get("customerId"))))
        throw Problem.missing();
      rows.add(row);
    }
    return rows;
  }
}

@RestController
@RequestMapping("/api/v1")
class CommerceController {
  private final CommerceService commerce;
  private final IdentityService identity;

  CommerceController(CommerceService commerce, IdentityService identity) {
    this.commerce = commerce;
    this.identity = identity;
  }

  @GetMapping("/products")
  Object products() {
    return commerce.products(identity.current());
  }

  @GetMapping("/orders")
  Object orders() {
    return commerce.orders(identity.current());
  }

  @GetMapping("/orders/{id}")
  Object order(@PathVariable String id) {
    return commerce.order(identity.current(), id);
  }

  @GetMapping("/orders/{id}/logistics")
  Object logistics(@PathVariable String id) {
    return commerce.logistics(identity.current(), id);
  }
}
