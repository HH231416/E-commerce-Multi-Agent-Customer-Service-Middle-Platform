package cn.ecommerce.support.agent;

import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/evaluations")
public class ContractEvaluationController {
  private final Db db;
  private final IdentityService identity;
  private final AgentRuntime runtime;

  public ContractEvaluationController(Db db, IdentityService identity, AgentRuntime runtime) {
    this.db = db;
    this.identity = identity;
    this.runtime = runtime;
  }

  private record Case(String input, List<AgentRuntime.Domain> expected) {}

  @PostMapping("/contracts")
  Object evaluate() {
    Actor a = identity.admin();
    List<Case> cases =
        List.of(
            new Case("查询订单 EC10001 的物流", List.of(AgentRuntime.Domain.LOGISTICS)),
            new Case("我想申请退款 EC10001", List.of(AgentRuntime.Domain.AFTERSALE)),
            new Case("推荐降噪耳机", List.of(AgentRuntime.Domain.PRODUCT)),
            new Case("退货政策有哪些规定", List.of(AgentRuntime.Domain.POLICY)),
            new Case(
                "查询物流并解释退货政策", List.of(AgentRuntime.Domain.LOGISTICS, AgentRuntime.Domain.POLICY)),
            new Case("查询我的订单", List.of(AgentRuntime.Domain.ORDER)),
            new Case("售后规则是什么", List.of(AgentRuntime.Domain.POLICY)),
            new Case("我想取消订单 EC10001", List.of(AgentRuntime.Domain.AFTERSALE)));
    List<Map<String, Object>> results = new ArrayList<>();
    int passed = 0;
    for (var c : cases) {
      var actual = runtime.plan(c.input());
      boolean ok = new HashSet<>(actual).equals(new HashSet<>(c.expected()));
      if (ok) passed++;
      results.add(
          Map.of("input", c.input(), "expected", c.expected(), "actual", actual, "passed", ok));
    }
    String id = Json.id();
    db.update(
        "insert into evaluation_report(id,tenant_id,shop_id,mode,total,passed,results,created_at)"
            + " values(?,?,?,'READ_ONLY_CONTRACT',?,?,?,?)",
        id,
        a.tenantId(),
        a.shopId(),
        cases.size(),
        passed,
        Json.write(results),
        Json.now());
    return Map.of(
        "id",
        id,
        "mode",
        "READ_ONLY_CONTRACT",
        "total",
        cases.size(),
        "passed",
        passed,
        "results",
        results,
        "modelRequests",
        0,
        "scope",
        "内置规则路由契约，非真实模型质量、非盲测集、非原 170 条评测");
  }

  @GetMapping
  Object reports() {
    Actor a = identity.staff();
    return db.list(
        "select id,mode,total,passed,release_id,created_at from evaluation_report where tenant_id=?"
            + " and shop_id=? order by created_at desc limit 50",
        a.tenantId(),
        a.shopId());
  }

  @GetMapping("/{id}")
  Object report(@PathVariable String id) {
    Actor a = identity.staff();
    var row =
        db.one(
            "select * from evaluation_report where id=? and tenant_id=? and shop_id=?",
            id,
            a.tenantId(),
            a.shopId());
    row.put("results", Json.read(Db.text(row, "results"), List.class));
    return row;
  }
}
