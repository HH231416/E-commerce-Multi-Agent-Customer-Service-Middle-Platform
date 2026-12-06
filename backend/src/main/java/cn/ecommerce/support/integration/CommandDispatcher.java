package cn.ecommerce.support.integration;

import cn.ecommerce.support.aftersale.*;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 网络请求在事务外；超时后查询原业务号，绝不换号重发资金动作。 */
@Component
public class CommandDispatcher {
  private final Db db;
  private final TransactionTemplate tx;
  private final CommerceConnector connector;
  private final CommandService outcomes;
  private final boolean enabled;

  public CommandDispatcher(
      Db db,
      TransactionTemplate tx,
      CommerceConnector connector,
      CommandService outcomes,
      @Value("${platform.workers-enabled:true}") boolean enabled) {
    this.db = db;
    this.tx = tx;
    this.connector = connector;
    this.outcomes = outcomes;
    this.enabled = enabled;
  }

  @Scheduled(fixedDelay = 2000, initialDelay = 4000)
  public void tick() {
    if (!enabled || !connector.remote()) return;
    for (var row :
        db.list(
            "select c.id from action_command c join outbox_event e on e.aggregate_id=c.id join"
                + " shop_order o on o.id=c.order_id where o.source_system<>'LOCAL_MALL' and"
                + " e.status<>'DEAD' and e.available_at<=? and c.lease_until<=? and c.status in"
                + " ('CREATED','DISPATCHING','UNKNOWN','PROCESSING') order by c.created_at limit 8",
            Json.now(),
            Json.now())) dispatch(Db.text(row, "id"));
  }

  public void dispatch(String id) {
    if (db.count(
            "select count(*) from action_command c join shop_order o on o.id=c.order_id where"
                + " c.id=? and o.source_system='LOCAL_MALL'",
            id)
        > 0) throw Problem.conflict("本地商城售后不能发送给外部OMS");
    if (!connector.remote()) throw new Problem(503, "connector_disabled", "未启用远程交易连接器");
    Map<String, Object> command =
        tx.execute(
            status -> {
              var c = db.one("select * from action_command where id=? for update", id);
              String state = Db.text(c, "status");
              if (Set.of("SUCCEEDED", "FAILED").contains(state)
                  || Db.number(c, "leaseUntil") > Json.now()) return null;
              boolean first = state.equals("CREATED");
              String lease = Json.id();
              db.update(
                  "update action_command set status=?,lease_token=?,lease_until=?,updated_at=?"
                      + " where id=?",
                  first ? "DISPATCHING" : "UNKNOWN",
                  lease,
                  Json.now() + 15000,
                  Json.now(),
                  id);
              var data =
                  db.one(
                      "select c.*,a.customer_id,a.items_json,d.quote_id as original_quote from"
                          + " action_command c join aftersale_case a on a.id=c.case_id join"
                          + " aftersale_draft d on d.id=a.draft_id where c.id=?",
                      id);
              data.put("first", first);
              data.put("lease", lease);
              data.put("quoteId", data.get("originalQuote"));
              return data;
            });
    if (command == null) return;
    try {
      var response =
          Boolean.TRUE.equals(command.get("first"))
              ? connector.execute(command, ItemAftersaleService.items(command))
              : connector.status(command);
      String state = Objects.toString(response.get("status"), "UNKNOWN");
      if (!Objects.equals(command.get("externalId"), response.get("externalId"))
          || !Objects.equals(command.get("currency"), response.get("currency"))
          || CommerceConnector.integer(response, "amountMinor")
              != Db.number(command, "amountMinor"))
        throw new Problem(502, "invalid_commerce_response", "交易结果的业务号、币种或金额不匹配");
      boolean current =
          Boolean.TRUE.equals(
              tx.execute(
                  s -> {
                    var c = db.one("select * from action_command where id=? for update", id);
                    if (!Objects.equals(c.get("leaseToken"), command.get("lease"))
                        || Set.of("SUCCEEDED", "FAILED").contains(c.get("status"))) return false;
                    db.update(
                        "update action_command set status=?,updated_at=?,lease_until=0 where id=?",
                        Set.of("SUCCEEDED", "FAILED", "PROCESSING", "ACCEPTED").contains(state)
                            ? "PROCESSING"
                            : "UNKNOWN",
                        Json.now(),
                        id);
                    scheduleNext(id, Set.of("SUCCEEDED", "FAILED").contains(state));
                    return true;
                  }));
      if (current && Set.of("SUCCEEDED", "FAILED").contains(state))
        outcomes.outcome(
            "query-" + id + "-" + state,
            id,
            state,
            Db.number(command, "amountMinor"),
            Db.text(command, "externalId"));
    } catch (Exception ex) {
      tx.executeWithoutResult(
          s -> {
            var c = db.one("select * from action_command where id=? for update", id);
            if (Objects.equals(c.get("leaseToken"), command.get("lease"))
                && !Set.of("SUCCEEDED", "FAILED").contains(c.get("status"))) {
              db.update(
                  "update action_command set status='UNKNOWN',lease_until=0,updated_at=? where"
                      + " id=?",
                  Json.now(),
                  id);
              scheduleNext(id, false);
              db.audit(
                  Db.text(command, "tenantId"),
                  "connector",
                  "command.query_required",
                  id,
                  Map.of("reason", "remote_outcome_unconfirmed"));
            }
          });
    }
  }

  private void scheduleNext(String id, boolean terminal) {
    long attempts = db.count("select attempts from outbox_event where aggregate_id=?", id) + 1;
    String next = terminal ? "DELIVERED" : attempts >= 20 ? "DEAD" : "QUERY_REQUIRED";
    long delay = Math.min(60000, 1000L << Math.min(6, attempts));
    db.update(
        "update outbox_event set attempts=?,status=?,available_at=? where aggregate_id=?",
        attempts,
        next,
        Json.now() + delay,
        id);
  }
}
