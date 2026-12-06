package cn.ecommerce.support.integration;

import cn.ecommerce.support.shared.*;
import java.nio.file.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@org.springframework.core.annotation.Order(0)
@Profile({"sandbox", "test"})
public class SandboxSeed implements ApplicationRunner {
  private final Db db;
  private final PasswordEncoder encoder;
  private final String configured;

  public SandboxSeed(
      Db db, PasswordEncoder encoder, @Value("${platform.sandbox-password:}") String configured) {
    this.db = db;
    this.encoder = encoder;
    this.configured = configured;
  }

  @Override
  @Transactional
  public void run(ApplicationArguments args) throws Exception {
    if (db.count("select count(*) from tenant") > 0) return;
    String password = configured;
    if (password.isBlank()) {
      password = "Demo!" + UUID.randomUUID();
      Path access = Path.of("data/sandbox-access.txt");
      Files.createDirectories(access.getParent());
      Files.writeString(
          access,
          "仅供本地沙箱使用\n账号：buyer / buyer2 / support / support2 / admin / outsider\n密码："
              + password
              + "\n");
    }
    String hash = encoder.encode(password);
    long now = Json.now();
    db.update("insert into tenant(id,name) values('demo','青禾电商'),('other','隔离测试商家')");
    db.update(
        "insert into shop(id,tenant_id,name)"
            + " values('shop-demo','demo','青禾生活旗舰店'),('shop-demo-2','demo','青禾数码专营店'),('shop-other','other','另一家店铺')");
    for (String[] a :
        List.of(
            new String[] {"buyer", "demo", "shop-demo", "林小夏", "CUSTOMER"},
            new String[] {"buyer2", "demo", "shop-demo", "陈晓", "CUSTOMER"},
            new String[] {"support", "demo", "shop-demo", "客服小禾", "SUPPORT"},
            new String[] {"support2", "demo", "shop-demo", "客服小青", "SUPPORT"},
            new String[] {"admin", "demo", "shop-demo", "服务主管", "ADMIN"},
            new String[] {"outsider", "other", "shop-other", "隔离买家", "CUSTOMER"}))
      db.update(
          "insert into account(id,tenant_id,shop_id,username,password_hash,display_name,role)"
              + " values(?,?,?,?,?,?,?)",
          a[0],
          a[1],
          a[2],
          a[0],
          hash,
          a[3],
          a[4]);
    db.update(
        "insert into shop_membership(account_id,tenant_id,shop_id,role) select"
            + " id,tenant_id,shop_id,role from account");
    db.update(
        "insert into shop_membership(account_id,tenant_id,shop_id,role)"
            + " values('admin','demo','shop-demo-2','ADMIN'),('support','demo','shop-demo-2','SUPPORT'),('buyer','demo','shop-demo-2','CUSTOMER')");
    db.update(
        "insert into saved_reply(id,tenant_id,shop_id,title,content,created_at)"
            + " values('reply-welcome','demo','shop-demo','核验订单','你好，我会先核对订单信息，请稍等。',?)",
        now);
    db.update(
        "insert into product(id,tenant_id,shop_id,name,description,price_minor,stock)"
            + " values('P1001','demo','shop-demo','轻羽降噪耳机','蓝牙 5.3，主动降噪，单次续航 8"
            + " 小时，支持双设备连接。',29900,120),('P1002','demo','shop-demo','云感人体工学椅','可调腰托、头枕和扶手，适合长时间办公。',89900,35),('P2001','other','shop-other','隔离商品','隔离验证数据',10000,10)");
    order("EC10001", "buyer", "P1001", "PAID", 29900, "订单已付款，仓库尚未发货", null, now);
    order("EC10002", "buyer", "P1002", "SHIPPED", 89900, "顺丰 SF10002：运输中，预计两个工作日内送达", null, now);
    order(
        "EC10003", "buyer", "P1001", "DELIVERED", 29900, "已签收，可核验售后申请资格", now - 2 * 86400000L, now);
    order("EC10004", "buyer2", "P1001", "PAID", 29900, "其他买家订单", null, now);
    db.update(
        "insert into"
            + " shop_order(id,tenant_id,shop_id,customer_id,product_id,status,paid_minor,tracking,created_at)"
            + " values('OTHER001','other','shop-other','outsider','P2001','PAID',10000,'外租户订单',?)",
        now);
    db.update(
        "insert into"
            + " order_item(id,order_id,product_id,quantity,paid_minor,refunded_minor,reserved_minor)"
            + " select id||'-1',id,product_id,1,paid_minor,refunded_minor,reserved_minor from"
            + " shop_order");
    String doc = "policy-initial", release = "release-initial";
    db.update(
        "insert into"
            + " knowledge_document(id,tenant_id,shop_id,title,content,visibility,status,effective_from,effective_to,checksum,created_by,created_at)"
            + " values(?,?,?,?,?,?,?,?,?,?,?,?)",
        doc,
        "demo",
        "shop-demo",
        "退货退款与物流服务说明",
        "已付款未发货订单可申请取消，最终以订单系统核验为准。\n"
            + "已签收商品在签收后七天内，可申请退货审核；商品应保持完好，特殊品类需要人工核验。\n"
            + "退款申请需客户确认并由商家审核。退货订单收到退件并核验后处理退款，资金到账时间以支付渠道结果为准。\n"
            + "物流运输中可查询轨迹，派送异常请联系人工客服。",
        "PUBLIC",
        "APPROVED",
        0L,
        4102444800000L,
        "sandbox-v1",
        "admin",
        now);
    db.update(
        "insert into"
            + " knowledge_release(id,tenant_id,shop_id,status,index_name,document_ids,created_at)"
            + " values(?,?,?,'READY',?,?,?)",
        release,
        "demo",
        "shop-demo",
        "local",
        Json.write(List.of(doc)),
        now);
    db.update(
        "insert into knowledge_active(shop_id,tenant_id,release_id,version)"
            + " values('shop-demo','demo',?,1)",
        release);
  }

  private void order(
      String id,
      String buyer,
      String product,
      String status,
      long price,
      String tracking,
      Long signed,
      long now) {
    db.update(
        "insert into"
            + " shop_order(id,tenant_id,shop_id,customer_id,product_id,status,paid_minor,tracking,signed_at,created_at)"
            + " values(?,'demo','shop-demo',?,?,?,?,?,?,?)",
        id,
        buyer,
        product,
        status,
        price,
        tracking,
        signed,
        now);
  }
}
