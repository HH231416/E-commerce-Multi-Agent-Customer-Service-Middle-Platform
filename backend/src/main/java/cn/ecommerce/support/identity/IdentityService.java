package cn.ecommerce.support.identity;

import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Service
public class IdentityService {
  private final Db db;
  private final PasswordEncoder passwords;
  private final String dummyHash;

  public IdentityService(Db db, PasswordEncoder passwords) {
    this.db = db;
    this.passwords = passwords;
    this.dummyHash = passwords.encode(UUID.randomUUID().toString());
  }

  public Actor current() {
    var auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth == null || !auth.isAuthenticated() || auth.getName().equals("anonymousUser"))
      throw new Problem(401, "unauthenticated", "请先登录");
    Actor base = byUsername(auth.getName());
    if (RequestContextHolder.getRequestAttributes()
        instanceof ServletRequestAttributes attributes) {
      var session = attributes.getRequest().getSession(false);
      if (session != null && session.getAttribute("activeShop") instanceof String shop)
        return inShop(base, shop);
    }
    return base;
  }

  public Actor byUsername(String username) {
    return actor(
        db.optional("select * from account where username=? and enabled=true", username)
            .orElseThrow(() -> new Problem(401, "unauthenticated", "登录已失效")));
  }

  public Actor byId(String id) {
    return actor(db.one("select * from account where id=? and enabled=true", id));
  }

  public Actor inShop(Actor actor, String shop) {
    var membership =
        db.one(
            "select m.* from shop_membership m join shop s on s.id=m.shop_id and"
                + " s.tenant_id=m.tenant_id where m.account_id=? and m.tenant_id=? and m.shop_id=?",
            actor.id(),
            actor.tenantId(),
            shop);
    return new Actor(
        actor.id(),
        actor.tenantId(),
        shop,
        actor.username(),
        actor.displayName(),
        Db.text(membership, "role"));
  }

  public List<Map<String, Object>> shops(Actor actor) {
    return db.list(
        "select s.id,s.name,m.role from shop_membership m join shop s on s.id=m.shop_id and"
            + " s.tenant_id=m.tenant_id where m.account_id=? and m.tenant_id=? order by s.id",
        actor.id(),
        actor.tenantId());
  }

  public Actor authenticate(String username, String password) {
    var account = db.optional("select * from account where username=? and enabled=true", username);
    boolean valid =
        passwords.matches(password, account.map(r -> Db.text(r, "passwordHash")).orElse(dummyHash));
    if (!valid || account.isEmpty()) throw new Problem(401, "invalid_credentials", "账号或密码错误");
    return actor(account.get());
  }

  public Actor staff() {
    Actor a = current();
    if (!a.staff()) throw new Problem(403, "forbidden", "该操作需要员工权限");
    return a;
  }

  public Actor admin() {
    Actor a = current();
    if (!a.admin()) throw new Problem(403, "forbidden", "该操作需要管理员权限");
    return a;
  }

  public Map<String, Object> conversation(Actor a, String id, boolean lock) {
    var row =
        db.one(
            "select * from conversation where id=? and tenant_id=? and shop_id=?"
                + (lock ? " for update" : ""),
            id,
            a.tenantId(),
            a.shopId());
    if (!a.staff() && !a.id().equals(row.get("customerId"))) throw Problem.missing();
    return row;
  }

  public Map<String, Object> order(Actor a, String id, boolean lock) {
    var row =
        db.one(
            "select * from shop_order where id=? and tenant_id=? and shop_id=?"
                + (lock ? " for update" : ""),
            id,
            a.tenantId(),
            a.shopId());
    if (!a.staff() && !a.id().equals(row.get("customerId"))) throw Problem.missing();
    return row;
  }

  private Actor actor(Map<String, Object> row) {
    return new Actor(
        Db.text(row, "id"),
        Db.text(row, "tenantId"),
        Db.text(row, "shopId"),
        Db.text(row, "username"),
        Db.text(row, "displayName"),
        Db.text(row, "role"));
  }
}
