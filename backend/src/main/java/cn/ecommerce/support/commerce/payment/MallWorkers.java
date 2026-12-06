package cn.ecommerce.support.commerce.payment;

import cn.ecommerce.support.aftersale.CommandService;
import cn.ecommerce.support.shared.*;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class MallWorkers {
  private final Db db;
  private final PaymentService payments;
  private final CommandService commands;
  private final boolean enabled;

  public MallWorkers(
      Db db,
      PaymentService payments,
      CommandService commands,
      @Value("${platform.workers-enabled:true}") boolean enabled) {
    this.db = db;
    this.payments = payments;
    this.commands = commands;
    this.enabled = enabled;
  }

  @Scheduled(fixedDelay = 2000, initialDelay = 4000)
  public void recover() {
    if (!enabled) return;
    for (var o :
        db.list(
            "select id from shop_order where source_system='LOCAL_MALL' and"
                + " status='PENDING_PAYMENT' and expires_at<? order by created_at limit 10",
            Json.now())) safely(() -> payments.expire(Db.text(o, "id")));
    for (var p :
        db.list(
            "select id from payment_order where provider='http' and status in"
                + " ('PROCESSING','PENDING','UNKNOWN') and next_attempt_at<=? and lease_until<=?"
                + " order by updated_at limit 5",
            Json.now(),
            Json.now())) safely(() -> payments.perform(Db.text(p, "id"), "query"));
    for (var c :
        db.list(
            "select c.* from action_command c join shop_order o on o.id=c.order_id where"
                + " o.source_system='LOCAL_MALL' and c.status in ('CREATED','PROCESSING','UNKNOWN')"
                + " order by c.created_at limit 10"))
      safely(
          () -> {
            String id = Db.text(c, "id");
            if (c.get("status").equals("CREATED")) commands.dispatch(id);
            if (Db.number(c, "amountMinor") == 0)
              commands.outcome("mall-execute-" + id, id, "SUCCEEDED", 0, Db.text(c, "externalId"));
          });
    for (var r :
        db.list(
            "select * from refund_order where status='CREATED' or (status in"
                + " ('PROCESSING','UNKNOWN') and updated_at<?) order by created_at limit 5",
            Json.now() - 30_000)) safely(() -> payments.executeRefund(Db.text(r, "id")));
    for (var r :
        db.list(
            "select r.*,c.external_id,c.status as command_status from refund_order r join"
                + " action_command c on c.id=r.command_id where r.status in ('SUCCEEDED','FAILED')"
                + " and c.status not in ('SUCCEEDED','FAILED') order by r.created_at limit 10"))
      safely(
          () ->
              commands.outcome(
                  "mall-refund-" + r.get("id"),
                  Db.text(r, "commandId"),
                  Db.text(r, "status"),
                  Db.number(r, "amountMinor"),
                  Db.text(r, "externalId")));
  }

  private void safely(Runnable action) {
    try {
      action.run();
    } catch (Exception ex) {
      LoggerFactory.getLogger(MallWorkers.class)
          .warn("商城任务未确认，将保留原业务号重试：{}", ex.getClass().getSimpleName());
    }
  }
}
