package cn.ecommerce.support.operations;

import cn.ecommerce.support.shared.Db;
import io.micrometer.core.instrument.*;
import org.springframework.stereotype.Component;

@Component
public class PlatformMetrics {
  public PlatformMetrics(Db db, MeterRegistry registry) {
    for (String state : new String[] {"QUEUED", "RUNNING", "FAILED"})
      Gauge.builder(
              "support.agent.runs",
              db,
              d -> d.count("select count(*) from agent_run where status=?", state))
          .tag("status", state)
          .register(registry);
    Gauge.builder(
            "support.handoff.waiting",
            db,
            d -> d.count("select count(*) from handoff_request where status='WAITING'"))
        .register(registry);
    Gauge.builder(
            "support.commands.unknown",
            db,
            d -> d.count("select count(*) from action_command where status='UNKNOWN'"))
        .register(registry);
    Gauge.builder(
            "support.outbox.pending",
            db,
            d -> d.count("select count(*) from outbox_event where status='PENDING'"))
        .register(registry);
  }
}
