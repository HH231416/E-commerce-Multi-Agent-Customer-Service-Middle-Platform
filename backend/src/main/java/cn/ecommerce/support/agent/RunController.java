package cn.ecommerce.support.agent;

import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import jakarta.annotation.PreDestroy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1/runs")
public class RunController {
  private final RunService runs;
  private final IdentityService identity;
  private final Db db;
  private final ExecutorService streams = Executors.newVirtualThreadPerTaskExecutor();
  private final Semaphore slots = new Semaphore(200);

  public RunController(RunService runs, IdentityService identity, Db db) {
    this.runs = runs;
    this.identity = identity;
    this.db = db;
  }

  @GetMapping("/{id}")
  Object get(@PathVariable String id) {
    var run = runs.get(identity.current(), id);
    return Map.of(
        "id",
        id,
        "status",
        run.get("status"),
        "result",
        run.get("result") == null ? Map.of() : Json.map(run.get("result")),
        "errorCode",
        Db.text(run, "errorCode"));
  }

  @PostMapping("/{id}/cancel")
  Object cancel(@PathVariable String id) {
    runs.cancel(identity.current(), id);
    return Map.of("ok", true);
  }

  @GetMapping(value = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  SseEmitter events(@PathVariable String id, @RequestParam(defaultValue = "0") @Min(0) int after) {
    Actor actor = identity.current();
    var initial = runs.get(actor, id);
    if (!slots.tryAcquire()) throw new Problem(429, "stream_limit", "连接数已达上限，请稍后重连");
    SseEmitter emitter = new SseEmitter(30_000L);
    var closed = new java.util.concurrent.atomic.AtomicBoolean(false);
    emitter.onCompletion(() -> closed.set(true));
    emitter.onTimeout(() -> closed.set(true));
    emitter.onError(ex -> closed.set(true));
    streams.submit(
        () -> {
          int cursor = after;
          try {
            for (int poll = 0; poll < 140 && !closed.get(); poll++) {
              var run = runs.get(actor, id);
              for (var event : runs.events(id, cursor)) {
                cursor = ((Number) event.get("sequenceNo")).intValue();
                emitter.send(
                    SseEmitter.event()
                        .id(Integer.toString(cursor))
                        .name(event.get("eventType").toString())
                        .data(
                            Map.of(
                                "runId",
                                id,
                                "conversationId",
                                initial.get("conversationId"),
                                "modeVersion",
                                initial.get("modeVersion"),
                                "sequence",
                                cursor,
                                "type",
                                event.get("eventType"),
                                "payload",
                                event.get("payload"))));
              }
              if (Set.of("COMPLETED", "FAILED", "CANCELLED").contains(run.get("status"))) {
                emitter.complete();
                return;
              }
              if (poll % 25 == 0) emitter.send(SseEmitter.event().comment("heartbeat"));
              Thread.sleep(200);
            }
            emitter.complete();
          } catch (Exception ex) {
            emitter.completeWithError(ex);
          } finally {
            slots.release();
          }
        });
    return emitter;
  }

  public record Feedback(@NotNull Boolean helpful, @Size(max = 1000) String note) {}

  @PostMapping("/{id}/feedback")
  Object feedback(@PathVariable String id, @Valid @RequestBody Feedback body) {
    Actor a = identity.current();
    if (a.staff()) throw new Problem(403, "customer_required", "评价由买家提交");
    runs.get(a, id);
    if (db.count("select count(*) from feedback where customer_id=? and run_id=?", a.id(), id) > 0)
      db.update(
          "update feedback set helpful=?,note=? where customer_id=? and run_id=?",
          body.helpful(),
          Objects.toString(body.note(), ""),
          a.id(),
          id);
    else
      db.update(
          "insert into feedback(id,tenant_id,customer_id,run_id,helpful,note,created_at)"
              + " values(?,?,?,?,?,?,?)",
          Json.id(),
          a.tenantId(),
          a.id(),
          id,
          body.helpful(),
          Objects.toString(body.note(), ""),
          Json.now());
    return Map.of("ok", true);
  }

  @PreDestroy
  void close() {
    streams.shutdownNow();
  }
}
