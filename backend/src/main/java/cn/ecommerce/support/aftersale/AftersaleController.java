package cn.ecommerce.support.aftersale;

import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class AftersaleController {
  private final AftersaleService service;
  private final cn.ecommerce.support.integration.RemoteAftersaleService remote;
  private final ItemAftersaleService items;
  private final ReplacementService replacements;
  private final cn.ecommerce.support.integration.CommandDispatcher dispatcher;
  private final CommandService commands;
  private final cn.ecommerce.support.commerce.payment.PaymentService payments;
  private final IdentityService identity;
  private final Db db;
  private final String callbackSecret;

  public AftersaleController(
      AftersaleService service,
      cn.ecommerce.support.integration.RemoteAftersaleService remote,
      ItemAftersaleService items,
      ReplacementService replacements,
      cn.ecommerce.support.integration.CommandDispatcher dispatcher,
      CommandService commands,
      IdentityService identity,
      Db db,
      @Value("${platform.callback-secret:}") String secret,
      cn.ecommerce.support.commerce.payment.PaymentService payments) {
    this.service = service;
    this.remote = remote;
    this.items = items;
    this.replacements = replacements;
    this.dispatcher = dispatcher;
    this.commands = commands;
    this.payments = payments;
    this.identity = identity;
    this.db = db;
    this.callbackSecret = secret;
  }

  public record Draft(
      String conversationId,
      String operation,
      java.util.List<ItemAftersaleService.Selection> items,
      @NotBlank String orderId,
      @NotBlank @Size(max = 500) String reason,
      @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,100}") String requestKey) {}

  public record Confirm(
      @Min(1) int version,
      @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,100}") String idempotencyKey) {}

  public record Review(boolean approved, @NotBlank @Size(max = 1000) String note) {}

  public record Outcome(
      @NotBlank String eventId,
      @NotBlank String commandId,
      @NotBlank String status,
      long amountMinor,
      @NotBlank String externalId,
      long occurredAt) {}

  public record Shipment(
      @NotBlank @Size(max = 100) String carrier,
      @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{4,120}") String trackingNo) {}

  @PostMapping("/aftersales/{id}/ship")
  Object ship(@PathVariable String id, @Valid @RequestBody Shipment body) {
    return replacements.ship(identity.admin(), id, body.carrier(), body.trackingNo());
  }

  @PostMapping("/aftersales/{id}/received")
  Object received(@PathVariable String id) {
    replacements.received(identity.current(), id);
    return Map.of("ok", true);
  }

  @GetMapping("/orders/{id}/eligibility")
  Object eligibility(@PathVariable String id) {
    if (remote.remote(id)) return remote.eligibility(identity.current(), id);
    return service.eligibility(identity.current(), id);
  }

  @PostMapping("/aftersale-drafts")
  Object prepare(@Valid @RequestBody Draft body) {
    if (remote.remote(body.orderId()))
      return remote.prepare(
          identity.current(),
          body.conversationId(),
          body.orderId(),
          body.operation(),
          body.items(),
          body.reason(),
          body.requestKey());
    if (body.operation() != null
        && Set.of("PARTIAL_REFUND", "EXCHANGE", "REPLACEMENT").contains(body.operation()))
      return items.prepare(
          identity.current(),
          body.conversationId(),
          body.orderId(),
          body.operation(),
          body.items(),
          body.reason(),
          body.requestKey());
    return service.prepare(
        identity.current(),
        body.conversationId(),
        body.orderId(),
        body.reason(),
        body.requestKey());
  }

  @GetMapping("/aftersale-drafts/{id}")
  Object draft(@PathVariable String id) {
    return service.draft(identity.current(), id);
  }

  @PostMapping("/aftersale-drafts/{id}/confirm")
  Object confirm(@PathVariable String id, @Valid @RequestBody Confirm body) {
    if (remote.remote(Db.text(service.draft(identity.current(), id), "orderId")))
      return remote.confirm(identity.current(), id, body.version(), body.idempotencyKey());
    return service.confirm(identity.current(), id, body.version(), body.idempotencyKey());
  }

  @GetMapping("/aftersales")
  Object list() {
    return service.list(identity.current());
  }

  @GetMapping("/aftersales/{id}")
  Object detail(@PathVariable String id) {
    return service.detail(identity.current(), id);
  }

  @PostMapping("/aftersales/{id}/reviews")
  Object review(@PathVariable String id, @Valid @RequestBody Review body) {
    return service.review(identity.admin(), id, body.approved(), body.note());
  }

  @PostMapping("/aftersales/{id}/receive-return")
  Object receive(@PathVariable String id) {
    return service.receiveReturn(identity.admin(), id);
  }

  @PostMapping("/aftersales/commands/{id}/reconcile")
  Object reconcile(@PathVariable String id, @RequestBody Map<String, String> body) {
    Actor a = identity.admin();
    var c =
        db.one(
            "select * from action_command where id=? and tenant_id=? and shop_id=?",
            id,
            a.tenantId(),
            a.shopId());
    if (db.count(
            "select count(*) from shop_order where id=? and source_system='LOCAL_MALL'",
            c.get("orderId"))
        > 0) {
      commands.dispatch(id);
      if (Db.number(c, "amountMinor") > 0) {
        var refund = db.one("select * from refund_order where command_id=?", id);
        payments.executeRefund(Db.text(refund, "id"));
        refund = db.one("select * from refund_order where command_id=?", id);
        if (Set.of("SUCCEEDED", "FAILED").contains(refund.get("status")))
          commands.outcome(
              "mall-reconcile-" + refund.get("id"),
              id,
              Db.text(refund, "status"),
              Db.number(c, "amountMinor"),
              Db.text(c, "externalId"));
      } else commands.outcome("mall-reconcile-" + id, id, "SUCCEEDED", 0, Db.text(c, "externalId"));
      return Map.of("ok", true, "simulation", false);
    }
    if (!commands.sandbox()) {
      dispatcher.dispatch(id);
      return Map.of("ok", true, "simulation", false);
    }
    if (!c.get("status").equals("UNKNOWN")) throw Problem.conflict("仅结果不明命令需要对账");
    commands.outcome(
        "sandbox-reconcile-" + id,
        id,
        body.getOrDefault("status", "SUCCEEDED"),
        Db.number(c, "amountMinor"),
        Db.text(c, "externalId"));
    return Map.of("ok", true, "simulation", true);
  }

  @PostMapping("/integrations/callback")
  Object callback(
      @RequestBody String raw,
      @RequestHeader(value = "X-Callback-Signature", defaultValue = "") String signature)
      throws Exception {
    if (callbackSecret.isBlank()) throw new Problem(503, "callback_disabled", "外部回调未启用");
    var mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(callbackSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    String expected = HexFormat.of().formatHex(mac.doFinal(raw.getBytes(StandardCharsets.UTF_8)));
    if (!MessageDigest.isEqual(
        expected.getBytes(StandardCharsets.US_ASCII),
        signature.getBytes(StandardCharsets.US_ASCII)))
      throw new Problem(403, "invalid_signature", "回调签名无效");
    Outcome o = Json.read(raw, Outcome.class);
    if (o.eventId() == null
        || o.eventId().length() > 120
        || o.commandId() == null
        || o.externalId() == null
        || Math.abs(Json.now() - o.occurredAt()) > 300_000) throw Problem.bad("回调内容或时间窗口无效");
    commands.outcome(o.eventId(), o.commandId(), o.status(), o.amountMinor(), o.externalId());
    return Map.of("ok", true);
  }
}
