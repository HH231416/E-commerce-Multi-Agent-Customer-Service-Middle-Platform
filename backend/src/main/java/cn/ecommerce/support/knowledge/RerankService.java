package cn.ecommerce.support.knowledge;

import cn.ecommerce.support.agent.RuntimeGate;
import cn.ecommerce.support.identity.Actor;
import cn.ecommerce.support.shared.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** 兼容 /rerank API。配置不完整直接拒绝启动，运行故障按明确策略降级并留痕。 */
@Service
public class RerankService {
  private final boolean enabled, failOpen;
  private final String url, key, model, format;
  private final double minimum;
  private final Db db;
  private final RuntimeGate gate;
  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(2))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();

  public RerankService(
      Db db,
      RuntimeGate gate,
      @Value("${platform.rerank.enabled:false}") boolean enabled,
      @Value("${platform.rerank.url:}") String url,
      @Value("${platform.rerank.api-key:}") String key,
      @Value("${platform.rerank.model:}") String model,
      @Value("${platform.rerank.minimum-score:0}") double minimum,
      @Value("${platform.rerank.fail-open:true}") boolean failOpen,
      @Value("${platform.rerank.format:standard}") String format) {
    this.db = db;
    this.gate = gate;
    this.enabled = enabled;
    this.url = url;
    this.key = key;
    this.model = model;
    this.minimum = minimum;
    this.failOpen = failOpen;
    this.format = format;
    if (enabled && (url.isBlank() || key.isBlank() || model.isBlank()))
      throw new IllegalStateException("启用精排需要 RERANK_URL、RERANK_API_KEY、RERANK_MODEL");
    if (!Set.of("standard", "dashscope").contains(format) || !Double.isFinite(minimum))
      throw new IllegalStateException("精排协议或阈值无效");
    if (enabled && !Set.of("http", "https").contains(URI.create(url).getScheme()))
      throw new IllegalStateException("精排只允许 HTTP(S)");
  }

  public List<KnowledgeService.Evidence> rank(
      Actor actor, String query, List<KnowledgeService.Evidence> candidates) {
    if (!enabled || candidates.isEmpty()) return candidates.stream().limit(3).toList();
    gate.acquire(actor);
    long started = Json.now();
    String status = "FAILED";
    try {
      Object payload =
          format.equals("dashscope")
              ? Map.of(
                  "model",
                  model,
                  "input",
                  Map.of(
                      "query",
                      query,
                      "documents",
                      candidates.stream().map(KnowledgeService.Evidence::content).toList()),
                  "parameters",
                  Map.of("top_n", Math.min(5, candidates.size()), "return_documents", false))
              : Map.of(
                  "model",
                  model,
                  "query",
                  query,
                  "documents",
                  candidates.stream().map(KnowledgeService.Evidence::content).toList(),
                  "top_n",
                  Math.min(5, candidates.size()),
                  "return_documents",
                  false);
      var req =
          HttpRequest.newBuilder(URI.create(url))
              .timeout(Duration.ofSeconds(3))
              .header("Authorization", "Bearer " + key)
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofString(Json.write(payload)))
              .build();
      var response = http.send(req, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200)
        throw new IllegalStateException("rerank_http_" + response.statusCode());
      var body = Json.map(response.body());
      Object raw = body.get("results");
      if (raw == null && body.get("output") instanceof Map<?, ?> output)
        raw = output.get("results");
      if (!(raw instanceof List<?> results))
        throw new IllegalArgumentException("invalid_rerank_response");
      Set<Integer> seen = new HashSet<>();
      List<KnowledgeService.Evidence> ranked = new ArrayList<>();
      for (Object item : results) {
        if (!(item instanceof Map<?, ?> result)
            || !(result.get("index") instanceof Number index)
            || !(result.get("relevance_score") instanceof Number score))
          throw new IllegalArgumentException("invalid_rerank_entry");
        int i = index.intValue();
        double s = score.doubleValue();
        if (i < 0
            || i >= candidates.size()
            || !seen.add(i)
            || !Double.isFinite(s)
            || index.doubleValue() != i) throw new IllegalArgumentException("invalid_rerank_index");
        if (s >= minimum) {
          var e = candidates.get(i);
          ranked.add(
              new KnowledgeService.Evidence(
                  e.id(),
                  e.documentId(),
                  e.title(),
                  e.content(),
                  e.releaseId(),
                  s,
                  e.method() + "+rerank"));
        }
      }
      status = "SUCCEEDED";
      return ranked.stream()
          .sorted(Comparator.comparingDouble(KnowledgeService.Evidence::score).reversed())
          .limit(3)
          .toList();
    } catch (Exception ex) {
      if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
      if (!failOpen) throw new Problem(503, "rerank_unavailable", "精排服务不可用，请稍后重试");
      return candidates.stream()
          .limit(3)
          .map(
              e ->
                  new KnowledgeService.Evidence(
                      e.id(),
                      e.documentId(),
                      e.title(),
                      e.content(),
                      e.releaseId(),
                      e.score(),
                      e.method() + "+rerank-degraded"))
          .toList();
    } finally {
      gate.release();
      db.update(
          "insert into"
              + " model_call(id,tenant_id,shop_id,purpose,model_name,status,duration_ms,created_at)"
              + " values(?,?,?,'knowledge.rerank',?,?,?,?)",
          Json.id(),
          actor.tenantId(),
          actor.shopId(),
          model,
          status,
          Json.now() - started,
          Json.now());
    }
  }
}
