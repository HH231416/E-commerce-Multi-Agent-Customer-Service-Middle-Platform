package cn.ecommerce.support.commerce.catalog;

import cn.ecommerce.support.shared.Db;
import org.springframework.boot.*;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 兼容历史商品和沙箱在 Flyway 之后创建的商品；不创建新业务订单。 */
@Component
@Order(100)
public class MallCatalogBootstrap implements ApplicationRunner {
  private final Db db;

  public MallCatalogBootstrap(Db db) {
    this.db = db;
  }

  @Override
  @Transactional
  public void run(ApplicationArguments args) {
    db.update(
        "insert into product_sku(id,product_id,tenant_id,shop_id,code,specifications,price_minor)"
            + " select p.id,p.id,p.tenant_id,p.shop_id,p.id,'标准款',p.price_minor from product p"
            + " where p.price_minor>0 and not exists(select 1 from product_sku s where"
            + " s.product_id=p.id)");
    db.update(
        "insert into inventory_stock(sku_id,on_hand) select s.id,p.stock from product_sku s join"
            + " product p on p.id=s.product_id where not exists(select 1 from inventory_stock i"
            + " where i.sku_id=s.id)");
  }
}
