package cn.ecommerce.support.commerce.customer;

import cn.ecommerce.support.commerce.MallRules;
import cn.ecommerce.support.identity.Actor;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AddressService {
  private final Db db;

  public AddressService(Db db) {
    this.db = db;
  }

  public record Input(String recipient, String phone, String region, String street) {}

  public List<Map<String, Object>> list(Actor a) {
    MallRules.buyer(a);
    return db.list(
        "select * from customer_address where tenant_id=? and shop_id=? and customer_id=? and"
            + " deleted=false order by id",
        a.tenantId(),
        a.shopId(),
        a.id());
  }

  public Map<String, Object> get(Actor a, String id) {
    MallRules.buyer(a);
    return db.one(
        "select * from customer_address where id=? and tenant_id=? and shop_id=? and customer_id=?"
            + " and deleted=false",
        id,
        a.tenantId(),
        a.shopId(),
        a.id());
  }

  @Transactional
  public Map<String, Object> save(Actor a, String id, Input input) {
    MallRules.buyer(a);
    String recipient = MallRules.text(input.recipient(), 80, "收件人"),
        phone = MallRules.text(input.phone(), 40, "电话"),
        region = MallRules.text(input.region(), 200, "省市区"),
        street = MallRules.text(input.street(), 300, "详细地址");
    if (!phone.matches("[+0-9 ()-]{6,40}")) throw Problem.bad("电话格式不正确");
    if (id == null) {
      id = Json.id();
      db.update(
          "insert into"
              + " customer_address(id,tenant_id,shop_id,customer_id,recipient,phone,region,street)"
              + " values(?,?,?,?,?,?,?,?)",
          id,
          a.tenantId(),
          a.shopId(),
          a.id(),
          recipient,
          phone,
          region,
          street);
    } else {
      get(a, id);
      db.update(
          "update customer_address set recipient=?,phone=?,region=?,street=?,version=version+1"
              + " where id=?",
          recipient,
          phone,
          region,
          street,
          id);
    }
    return get(a, id);
  }

  @Transactional
  public void delete(Actor a, String id) {
    get(a, id);
    db.update("update customer_address set deleted=true,version=version+1 where id=?", id);
  }
}
