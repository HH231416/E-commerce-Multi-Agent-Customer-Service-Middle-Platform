package cn.ecommerce.support.aftersale;

import cn.ecommerce.support.shared.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CommandService {
  private final Db db;
  private final boolean sandbox;
  private final ItemAftersaleService items;
  private final cn.ecommerce.support.commerce.payment.PaymentService payments;

  public CommandService(
      Db db,
      Environment environment,
      ItemAftersaleService items,
      cn.ecommerce.support.integration.CommerceConnector connector,
      cn.ecommerce.support.commerce.payment.PaymentService payments) {
    this.db = db;
    this.items = items;
    this.payments = payments;
    this.sandbox = environment.matchesProfiles("sandbox", "test") && !connector.remote();
  }

  @Transactional
  public void dispatch(String commandId) {
    var initial = db.one("select * from action_command where id=?", commandId);
    db.one("select id from shop_order where id=? for update", initial.get("orderId"));
    var c = db.one("select * from action_command where id=? for update", commandId);
    if (!c.get("status").equals("CREATED")) return;
    boolean mall =
        db.count(
                "select count(*) from shop_order where id=? and source_system='LOCAL_MALL'",
                c.get("orderId"))
            == 1;
    if (mall) payments.prepareRefund(c);
    else if (!sandbox) throw new Problem(503, "connector_not_verified", "正式交易连接器尚未验收，禁止执行");
    db.update(
        "update action_command set status='PROCESSING',updated_at=? where id=?",
        Json.now(),
        commandId);
    db.update(
        "update outbox_event set status='DELIVERED',attempts=attempts+1 where aggregate_id=?",
        commandId);
    db.audit(
        Db.text(c, "tenantId"),
        mall ? "mall" : "sandbox",
        "command.accepted",
        commandId,
        Map.of("simulation", !mall));
  }

  @Transactional
  public void outcome(
      String eventId, String commandId, String status, long amount, String externalId) {
    if (!Set.of("SUCCEEDED", "FAILED", "UNKNOWN").contains(status)) throw Problem.bad("无效执行结果");
    String payload = Json.write(List.of(commandId, status, amount, externalId));
    String hash = hash(payload);
    var initial = db.one("select * from action_command where id=?", commandId);
    db.one("select id from shop_order where id=? for update", initial.get("orderId"));
    var command = db.one("select * from action_command where id=? for update", commandId);
    var event = db.optional("select * from inbound_event where id=?", eventId);
    if (event.isPresent()) {
      if (!hash.equals(event.get().get("payloadHash"))) throw Problem.conflict("回调事件键对应的内容不一致");
      return;
    }
    if (amount != Db.number(command, "amountMinor")
        || !externalId.equals(command.get("externalId"))) throw Problem.conflict("外部请求号或金额不匹配");
    if (command.get("status").equals("CREATED")) throw Problem.conflict("命令尚未被外部系统受理");
    if (Set.of("SUCCEEDED", "FAILED").contains(command.get("status"))
        && !status.equals(command.get("status"))) throw Problem.conflict("终态不能被后续回调改写");
    db.update(
        "insert into inbound_event(id,tenant_id,command_id,payload_hash,created_at)"
            + " values(?,?,?,?,?)",
        eventId,
        command.get("tenantId"),
        commandId,
        hash,
        Json.now());
    if (status.equals(command.get("status"))) return;
    if (db.count(
            "select count(*) from shop_order where id=? and source_system='LOCAL_MALL'",
            command.get("orderId"))
        == 1) payments.requireRefundFact(command, status);
    db.update(
        "update action_command set status=?,updated_at=? where id=?",
        status,
        Json.now(),
        commandId);
    if (status.equals("SUCCEEDED")) {
      var aftersale = db.one("select * from aftersale_case where id=?", command.get("caseId"));
      if (Set.of("EXCHANGE", "REPLACEMENT").contains(command.get("operation"))) {
        if (amount != 0) throw Problem.conflict("换货补发命令不能携带退款金额");
        db.update(
            "insert into"
                + " replacement_delivery(id,case_id,tenant_id,shop_id,operation,status,created_at,updated_at)"
                + " values(?,?,?,?,?,'READY',?,?)",
            Json.id(),
            command.get("caseId"),
            command.get("tenantId"),
            command.get("shopId"),
            command.get("operation"),
            Json.now(),
            Json.now());
        db.update(
            "update aftersale_case set status='WAITING_SHIPMENT',updated_at=? where id=?",
            Json.now(),
            command.get("caseId"));
        db.audit(
            Db.text(command, "tenantId"),
            "integration",
            "replacement.accepted",
            commandId,
            Map.of());
        return;
      }
      items.release(aftersale, true);
      var order = db.one("select * from shop_order where id=?", command.get("orderId"));
      String next =
          command.get("operation").equals("CANCEL")
              ? "CANCELLED"
              : Db.number(order, "refundedMinor") + amount >= Db.number(order, "paidMinor")
                  ? "REFUNDED"
                  : Db.text(order, "status");
      if (db.update(
              "update shop_order set"
                  + " refunded_minor=refunded_minor+?,reserved_minor=reserved_minor-?,status=?,version=version+1"
                  + " where id=? and reserved_minor>=? and refunded_minor+?<=paid_minor",
              amount,
              amount,
              next,
              command.get("orderId"),
              amount,
              amount)
          != 1) throw Problem.conflict("退款配额校验失败，需人工对账");
      db.update(
          "update aftersale_case set status='COMPLETED',updated_at=? where id=?",
          Json.now(),
          command.get("caseId"));
    } else if (status.equals("FAILED")) {
      items.release(
          db.one("select * from aftersale_case where id=?", command.get("caseId")), false);
      db.update(
          "update shop_order set reserved_minor=reserved_minor-?,version=version+1 where id=?",
          amount,
          command.get("orderId"));
      db.update(
          "update aftersale_case set status='FAILED',updated_at=? where id=?",
          Json.now(),
          command.get("caseId"));
    }
    db.audit(
        Db.text(command, "tenantId"),
        "integration",
        "command." + status,
        commandId,
        Map.of("eventId", eventId, "amountMinor", amount));
  }

  public static String hash(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException(ex);
    }
  }

  public boolean sandbox() {
    return sandbox;
  }
}
