package cn.ecommerce.support.workbench;

import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class WorkbenchController {
  private final WorkbenchService service;
  private final IdentityService identity;
  private final Db db;

  public WorkbenchController(WorkbenchService service, IdentityService identity, Db db) {
    this.service = service;
    this.identity = identity;
    this.db = db;
  }

  public record Reason(@NotBlank @Size(max = 500) String reason) {}

  public record Reply(@NotBlank @Size(max = 4000) String content) {}

  public record Mode(@NotBlank String target, String nextStaffId) {}

  public record Transition(
      @NotBlank String target, @NotBlank @Size(max = 1000) String content, boolean internal) {}

  @PostMapping("/conversations/{id}/handoffs")
  Object handoff(@PathVariable String id, @Valid @RequestBody Reason body) {
    return service.handoff(identity.current(), id, body.reason());
  }

  @PostMapping("/workbench/heartbeat")
  Object heartbeat() {
    Actor a = identity.staff();
    db.update("update account set last_seen=? where id=?", Json.now(), a.id());
    return Map.of("ok", true);
  }

  @GetMapping("/workbench/queue")
  Object queue() {
    return service.queue(identity.staff());
  }

  @GetMapping("/workbench/staff")
  Object staff() {
    Actor a = identity.staff();
    return db.list(
        "select u.id,u.display_name,m.role,u.capacity,u.last_seen from account u join"
            + " shop_membership m on m.account_id=u.id where m.tenant_id=? and m.shop_id=? and"
            + " m.role<>'CUSTOMER' and u.enabled=true",
        a.tenantId(),
        a.shopId());
  }

  @GetMapping("/workbench/replies")
  Object replies() {
    Actor a = identity.staff();
    return db.list(
        "select * from saved_reply where tenant_id=? and shop_id=? order by created_at",
        a.tenantId(),
        a.shopId());
  }

  @PostMapping("/workbench/handoffs/{id}/claim")
  Object claim(@PathVariable String id) {
    return service.claim(identity.staff(), id);
  }

  @PostMapping("/workbench/conversations/{id}/messages")
  Object reply(@PathVariable String id, @Valid @RequestBody Reply body) {
    service.reply(identity.staff(), id, body.content());
    return Map.of("ok", true);
  }

  @PostMapping("/workbench/conversations/{id}/mode")
  Object mode(@PathVariable String id, @Valid @RequestBody Mode body) {
    service.mode(identity.staff(), id, body.target(), body.nextStaffId());
    return Map.of("ok", true);
  }

  @GetMapping("/tickets")
  Object tickets() {
    return service.tickets(identity.current());
  }

  @GetMapping("/tickets/{id}")
  Object ticket(@PathVariable String id) {
    return service.ticket(identity.current(), id);
  }

  @PostMapping("/tickets/{id}/transitions")
  Object transition(@PathVariable String id, @Valid @RequestBody Transition body) {
    service.transition(identity.current(), id, body.target(), body.content(), body.internal());
    return Map.of("ok", true);
  }
}
