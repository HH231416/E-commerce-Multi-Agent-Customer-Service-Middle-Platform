package cn.ecommerce.support.identity;

import cn.ecommerce.support.shared.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.*;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 首次生产环境仅创建显式配置的组织与管理员；不生成演示买家或订单。 */
@Component
@Profile("production")
public class ProductionBootstrap implements ApplicationRunner {
  private final Db db;
  private final PasswordEncoder encoder;
  private final String username, password;

  public ProductionBootstrap(
      Db db,
      PasswordEncoder encoder,
      @Value("${BOOTSTRAP_ADMIN_USERNAME:}") String username,
      @Value("${BOOTSTRAP_ADMIN_PASSWORD:}") String password) {
    this.db = db;
    this.encoder = encoder;
    this.username = username;
    this.password = password;
  }

  @Override
  @Transactional
  public void run(ApplicationArguments args) {
    if (db.count("select count(*) from tenant") > 0) return;
    if (!username.matches("[A-Za-z0-9_.-]{3,60}") || password.length() < 16)
      throw new IllegalStateException(
          "首次初始化需设置 BOOTSTRAP_ADMIN_USERNAME 和不少于 16 字符的 BOOTSTRAP_ADMIN_PASSWORD");
    String tenant = Json.id(), shop = Json.id(), account = Json.id();
    db.update("insert into tenant(id,name) values(?,?)", tenant, "商家组织");
    db.update("insert into shop(id,tenant_id,name) values(?,?,?)", shop, tenant, "默认店铺");
    db.update(
        "insert into account(id,tenant_id,shop_id,username,password_hash,display_name,role)"
            + " values(?,?,?,?,?,?,'ADMIN')",
        account,
        tenant,
        shop,
        username,
        encoder.encode(password),
        "系统管理员");
    db.update(
        "insert into shop_membership(account_id,tenant_id,shop_id,role) values(?,?,?,'ADMIN')",
        account,
        tenant,
        shop);
    db.audit(tenant, account, "platform.initialized", tenant, java.util.Map.of());
  }
}
