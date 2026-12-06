package cn.ecommerce.support.agent;

import cn.ecommerce.support.aftersale.CommandService;
import cn.ecommerce.support.shared.*;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class PlatformWorkers {
  private static final Logger LOG = LoggerFactory.getLogger(PlatformWorkers.class);
  private final Db db;
  private final RunService runs;
  private final AgentRuntime runtime;
  private final CommandService commands;
  private final boolean enabled;
  private final ThreadPoolExecutor pool =
      new ThreadPoolExecutor(
          4,
          4,
          0L,
          TimeUnit.MILLISECONDS,
          new ArrayBlockingQueue<>(16),
          new ThreadPoolExecutor.AbortPolicy());

  public PlatformWorkers(
      Db db,
      RunService runs,
      AgentRuntime runtime,
      CommandService commands,
      @Value("${platform.workers-enabled:true}") boolean enabled) {
    this.db = db;
    this.runs = runs;
    this.runtime = runtime;
    this.commands = commands;
    this.enabled = enabled;
  }

  @Scheduled(fixedDelay = 500, initialDelay = 2000)
  public void dispatch() {
    if (!enabled) return;
    for (var row :
        db.list("select id from agent_run where status='QUEUED' order by created_at,id limit 8")) {
      if (pool.getQueue().remainingCapacity() == 0) break;
      try {
        pool.execute(
            () -> {
              try {
                runs.claim(Db.text(row, "id")).ifPresent(runtime::execute);
              } catch (Exception ex) {
                LOG.warn("任务领取失败，将由恢复扫描重试");
              }
            });
      } catch (RejectedExecutionException ignored) {
        break;
      }
    }
    if (commands.sandbox()) {
      for (var c :
          db.list(
              "select c.id from action_command c join shop_order o on o.id=c.order_id where"
                  + " c.status='CREATED' and o.source_system<>'LOCAL_MALL' order by c.created_at"
                  + " limit 5")) commands.dispatch(Db.text(c, "id"));
      for (var c :
          db.list(
              "select c.* from action_command c join shop_order o on o.id=c.order_id where"
                  + " c.status='PROCESSING' and o.source_system<>'LOCAL_MALL' and c.updated_at<?"
                  + " limit 5",
              Json.now() - 1500))
        commands.outcome(
            "sandbox-complete-" + c.get("id"),
            Db.text(c, "id"),
            "SUCCEEDED",
            Db.number(c, "amountMinor"),
            Db.text(c, "externalId"));
    }
  }

  @Scheduled(fixedDelay = 10000, initialDelay = 5000)
  public void recover() {
    if (enabled) runs.recover();
  }

  @PreDestroy
  void close() {
    pool.shutdownNow();
  }
}
