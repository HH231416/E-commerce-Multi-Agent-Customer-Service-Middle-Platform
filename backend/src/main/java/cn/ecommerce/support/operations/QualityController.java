package cn.ecommerce.support.operations;

import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.knowledge.KnowledgeService;
import cn.ecommerce.support.shared.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/quality")
public class QualityController {
  private final Db db;
  private final IdentityService identity;
  private final KnowledgeService knowledge;

  public QualityController(Db db, IdentityService identity, KnowledgeService knowledge) {
    this.db = db;
    this.identity = identity;
    this.knowledge = knowledge;
  }

  public record Review(@NotBlank String status, @NotBlank @Size(max = 1000) String note) {}

  public record Candidate(
      @NotBlank @Size(max = 200) String title, @NotBlank @Size(max = 200000) String content) {}

  public record Reply(
      @NotBlank @Size(max = 100) String title, @NotBlank @Size(max = 2000) String content) {}

  @GetMapping("/feedback")
  Object feedback() {
    Actor a = identity.staff();
    return db.list(
        "select f.* from feedback f join agent_run r on r.id=f.run_id join conversation c on"
            + " c.id=r.conversation_id where f.tenant_id=? and c.shop_id=? order by f.created_at"
            + " desc limit 200",
        a.tenantId(),
        a.shopId());
  }

  @PostMapping("/feedback/{id}/review")
  @Transactional
  Object review(@PathVariable String id, @Valid @RequestBody Review body) {
    Actor a = identity.admin();
    feedback(a, id);
    if (!Set.of("CONFIRMED", "DISMISSED", "KNOWLEDGE_GAP").contains(body.status()))
      throw Problem.bad("无效复核状态");
    db.update(
        "update feedback set review_status=?,review_note=? where id=?",
        body.status(),
        body.note(),
        id);
    db.audit(a.tenantId(), a.id(), "feedback.reviewed", id, Map.of("status", body.status()));
    return Map.of("ok", true);
  }

  @PostMapping("/feedback/{id}/knowledge-candidate")
  Object candidate(@PathVariable String id, @Valid @RequestBody Candidate body) {
    Actor a = identity.admin();
    feedback(a, id);
    return knowledge.create(a, body.title(), body.content(), "PUBLIC", 0L, 4102444800000L, null);
  }

  private Map<String, Object> feedback(Actor a, String id) {
    return db.one(
        "select f.* from feedback f join agent_run r on r.id=f.run_id join conversation c on"
            + " c.id=r.conversation_id where f.id=? and f.tenant_id=? and c.shop_id=?",
        id,
        a.tenantId(),
        a.shopId());
  }

  @PostMapping("/saved-replies")
  Object reply(@Valid @RequestBody Reply body) {
    Actor a = identity.admin();
    String id = Json.id();
    db.update(
        "insert into saved_reply(id,tenant_id,shop_id,title,content,created_at)"
            + " values(?,?,?,?,?,?)",
        id,
        a.tenantId(),
        a.shopId(),
        body.title(),
        body.content(),
        Json.now());
    return Map.of("id", id);
  }
}
