package cn.ecommerce.support.integration;

import cn.ecommerce.support.aftersale.*;
import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class RemoteAftersaleService {
  private final CommerceConnector connector;
  private final OrderProjection projection;
  private final AftersaleService whole;
  private final ItemAftersaleService itemService;
  private final Db db;
  private final TransactionTemplate tx;

  public RemoteAftersaleService(
      CommerceConnector connector,
      OrderProjection projection,
      AftersaleService whole,
      ItemAftersaleService itemService,
      Db db,
      TransactionTemplate tx) {
    this.connector = connector;
    this.projection = projection;
    this.whole = whole;
    this.itemService = itemService;
    this.db = db;
    this.tx = tx;
  }

  public boolean remote() {
    return connector.remote();
  }

  public boolean remote(String orderId) {
    return connector.remote()
        && db.count(
                "select count(*) from shop_order where id=? and source_system='LOCAL_MALL'",
                orderId)
            == 0;
  }

  public Map<String, Object> prepare(
      Actor a,
      String conversation,
      String order,
      String operation,
      List<ItemAftersaleService.Selection> items,
      String reason,
      String key) {
    return prepareInternal(a, conversation, order, operation, items, reason, key, null);
  }

  public Map<String, Object> prepareFromRun(
      Actor a, Map<String, Object> run, String order, String reason) {
    return prepareInternal(
        a, Db.text(run, "conversationId"), order, null, null, reason, "run_" + run.get("id"), run);
  }

  private Map<String, Object> prepareInternal(
      Actor a,
      String conversation,
      String order,
      String operation,
      List<ItemAftersaleService.Selection> items,
      String reason,
      String key,
      Map<String, Object> run) {
    if (!remote(order)) {
      if (run != null) return whole.prepareFromRun(a, run, order, reason);
      if (operation != null
          && Set.of("PARTIAL_REFUND", "EXCHANGE", "REPLACEMENT").contains(operation))
        return itemService.prepare(a, conversation, order, operation, items, reason, key);
      return whole.prepare(a, conversation, order, reason, key);
    }
    if (a.staff()) throw new Problem(403, "customer_required", "草案由买家本人准备");
    if (items != null
        && items.stream()
            .anyMatch(
                i -> i == null || i.itemId() == null || i.itemId().isBlank() || i.quantity() < 1))
      throw Problem.bad("订单项或数量无效");
    var snapshot = connector.get(a, "/orders/" + CommerceConnector.encode(order));
    if (!order.equals(snapshot.get("id"))) throw Problem.missing();
    projection.sync(a, snapshot);
    String op =
        operation == null
            ? (snapshot.get("status").equals("PAID") ? "CANCEL" : "RETURN_REFUND")
            : operation;
    List<Map<String, Object>> selections =
        items == null
            ? List.of()
            : items.stream()
                .map(i -> Map.<String, Object>of("itemId", i.itemId(), "quantity", i.quantity()))
                .toList();
    var quote = connector.quote(a, order, op, selections);
    if (!Boolean.TRUE.equals(quote.get("eligible"))
        || CommerceConnector.integer(quote, "expiresAt") <= Json.now()
        || CommerceConnector.integer(snapshot, "version")
            != CommerceConnector.integer(quote, "orderVersion")
        || !Objects.equals(snapshot.get("currency"), quote.get("currency")))
      throw Problem.conflict("远程资格或报价版本不可用");
    return tx.execute(
        s -> {
          if (run != null) {
            var c = db.one("select * from conversation where id=? for update", conversation);
            var current = db.one("select * from agent_run where id=? for update", run.get("id"));
            if (!current.get("status").equals("RUNNING")
                || !Objects.equals(current.get("leaseToken"), run.get("leaseToken"))
                || Db.number(current, "leaseUntil") < Json.now()
                || !c.get("mode").equals("AI_ACTIVE")
                || Db.number(c, "modeVersion") != Db.number(run, "modeVersion"))
              throw Problem.conflict("运行已取消或接待模式已变化");
          }
          var draft =
              Set.of("PARTIAL_REFUND", "EXCHANGE", "REPLACEMENT").contains(op)
                  ? itemService.prepare(a, conversation, order, op, items, reason, key)
                  : whole.prepare(a, conversation, order, reason, key);
          if (!op.equals(draft.get("operation"))) throw Problem.conflict("请求类型与订单状态不符");
          if (CommerceConnector.integer(quote, "amountMinor") != Db.number(draft, "amountMinor"))
            throw Problem.conflict("交易系统与本地金额分摊不一致，禁止确认，请人工核验");
          String quoteId = Objects.toString(quote.get("quoteId"), "");
          if (quoteId.isBlank() || quoteId.length() > 100) throw Problem.bad("交易报价缺少可验证标识");
          long expires =
              Math.min(
                  CommerceConnector.integer(quote, "expiresAt"), Db.number(draft, "expiresAt"));
          db.update(
              "update aftersale_draft set quote_id=?,expires_at=? where id=? and"
                  + " status='AWAITING_CONFIRMATION'",
              quoteId,
              expires,
              draft.get("id"));
          return db.one("select * from aftersale_draft where id=?", draft.get("id"));
        });
  }

  public Map<String, Object> confirm(Actor a, String id, int version, String key) {
    var draft = whole.draft(a, id);
    if (!remote(Db.text(draft, "orderId"))) return whole.confirm(a, id, version, key);
    if (draft.get("status").equals("CONFIRMED")) return whole.confirm(a, id, version, key);
    String quoteId = Db.text(draft, "quoteId");
    if (quoteId.isBlank()) throw Problem.conflict("草案缺少远程报价，请重新准备");
    var quote = connector.get(a, "/aftersale-quotes/" + CommerceConnector.encode(quoteId));
    if (!Boolean.TRUE.equals(quote.get("eligible"))
        || !quoteId.equals(quote.get("quoteId"))
        || CommerceConnector.integer(quote, "expiresAt") <= Json.now()
        || CommerceConnector.integer(quote, "orderVersion") != Db.number(draft, "orderVersion")
        || CommerceConnector.integer(quote, "amountMinor") != Db.number(draft, "amountMinor")
        || !Objects.equals(quote.get("currency"), draft.get("currency")))
      throw Problem.conflict("交易报价已失效，请重新准备申请");
    return whole.confirm(a, id, version, key);
  }

  public Map<String, Object> eligibility(Actor a, String id) {
    if (!remote(id)) return whole.eligibility(a, id);
    var snapshot = connector.get(a, "/orders/" + CommerceConnector.encode(id));
    if (!id.equals(snapshot.get("id"))) throw Problem.missing();
    projection.sync(a, snapshot);
    return whole.eligibility(a, id);
  }
}
