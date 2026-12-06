package cn.ecommerce.support.agent;

import cn.ecommerce.support.identity.Actor;
import cn.ecommerce.support.shared.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.MessageAggregator;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.*;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class ModelGateway {
  private final Db db;
  private final RuntimeGate gate;
  private final boolean enabled;
  private final String modelName;
  private final OpenAiChatModel chat;
  private final OpenAiEmbeddingModel embeddings;

  public record Reply(AssistantMessage message) {}

  public ModelGateway(
      Db db,
      RuntimeGate gate,
      @Value("${platform.model.enabled:false}") boolean enabled,
      @Value("${platform.model.base-url}") String base,
      @Value("${platform.model.api-key:}") String key,
      @Value("${platform.model.name:}") String modelName,
      @Value("${platform.knowledge.embedding-model:}") String embeddingName) {
    this.db = db;
    this.gate = gate;
    this.enabled = enabled;
    this.modelName = modelName;
    if (enabled && (key.isBlank() || modelName.isBlank()))
      throw new IllegalStateException("启用模型前必须配置 MODEL_API_KEY 与 MODEL_NAME");
    chat =
        enabled
            ? OpenAiChatModel.builder()
                .options(
                    OpenAiChatOptions.builder()
                        .baseUrl(base)
                        .apiKey(key)
                        .model(modelName)
                        .temperature(0.1)
                        .maxTokens(1200)
                        .maxRetries(0)
                        .timeout(Duration.ofSeconds(8))
                        .build())
                .build()
            : null;
    embeddings =
        enabled && !embeddingName.isBlank()
            ? OpenAiEmbeddingModel.builder()
                .options(
                    OpenAiEmbeddingOptions.builder()
                        .baseUrl(base)
                        .apiKey(key)
                        .model(embeddingName)
                        .maxRetries(0)
                        .timeout(Duration.ofSeconds(8))
                        .build())
                .build()
            : null;
  }

  public boolean enabled() {
    return enabled;
  }

  public Reply call(
      Actor a,
      String runId,
      String purpose,
      List<Message> messages,
      List<ToolCallback> tools,
      long deadline) {
    if (chat == null) throw new Problem(503, "model_disabled", "当前运行在无付费模型的业务沙箱模式");
    long remaining = deadline - Json.now();
    if (remaining < 300) throw new Problem(504, "budget_exhausted", "任务总时间预算已耗尽");
    if (db.update(
            "update agent_run set model_calls=model_calls+1 where id=? and status='RUNNING' and"
                + " model_calls<6",
            runId)
        != 1) throw new Problem(429, "model_budget", "本轮模型调用预算已耗尽");
    gate.acquire(a);
    long start = Json.now();
    String status = "FAILED";
    Long in = null, out = null;
    try {
      var options =
          OpenAiChatOptions.builder()
              .timeout(Duration.ofMillis(Math.min(8000, remaining)))
              .toolCallbacks(tools)
              .build();
      var response = chat.call(new Prompt(messages, options));
      if (response.getResult() == null) throw new Problem(502, "empty_model_response", "模型未返回有效结果");
      var usage = response.getMetadata().getUsage();
      if (usage != null) {
        in = usage.getPromptTokens() == null ? null : usage.getPromptTokens().longValue();
        out = usage.getCompletionTokens() == null ? null : usage.getCompletionTokens().longValue();
      }
      status = "SUCCEEDED";
      return new Reply(response.getResult().getOutput());
    } finally {
      gate.release();
      record(a, runId, purpose, modelName, status, in, out, Json.now() - start);
    }
  }

  public float[] embed(Actor a, String text, String purpose) {
    if (embeddings == null)
      throw new Problem(503, "embedding_disabled", "Milvus 模式需要配置真实 Embedding 模型");
    gate.acquire(a);
    long start = Json.now();
    String status = "FAILED";
    try {
      float[] result = embeddings.embed(text);
      status = "SUCCEEDED";
      return result;
    } finally {
      gate.release();
      record(a, null, purpose, "embedding", status, null, null, Json.now() - start);
    }
  }

  public String stream(
      Actor a, String runId, List<Message> messages, long deadline, Consumer<String> delta) {
    if (chat == null) throw new Problem(503, "model_disabled", "未配置对话模型");
    long remaining = deadline - Json.now();
    if (remaining < 300) throw new Problem(504, "budget_exhausted", "生成预算已耗尽");
    if (db.update(
            "update agent_run set model_calls=model_calls+1 where id=? and status='RUNNING' and"
                + " model_calls<6",
            runId)
        != 1) throw new Problem(429, "model_budget", "模型调用预算已耗尽");
    gate.acquire(a);
    long started = Json.now();
    String status = "FAILED";
    var aggregate = new AtomicReference<ChatResponse>();
    StringBuilder answer = new StringBuilder();
    try {
      var options =
          OpenAiChatOptions.builder()
              .timeout(Duration.ofMillis(Math.min(8000, remaining)))
              .toolCallbacks(List.of())
              .streamUsage(true)
              .build();
      new MessageAggregator()
          .aggregate(
              chat.stream(new Prompt(messages, options))
                  .doOnNext(
                      chunk -> {
                        if (chunk.getResult() != null) {
                          String text = chunk.getResult().getOutput().getText();
                          if (text != null && !text.isEmpty()) {
                            answer.append(text);
                            delta.accept(text);
                          }
                        }
                      }),
              aggregate::set)
          .blockLast(Duration.ofMillis(Math.min(9000, remaining)));
      if (answer.isEmpty()) throw new Problem(502, "empty_answer", "模型没有返回正文");
      if (aggregate.get() == null
          || aggregate.get().getResult() == null
          || !Set.of("STOP", "stop")
              .contains(
                  Objects.toString(
                      aggregate.get().getResult().getMetadata().getFinishReason(), "")))
        throw new Problem(502, "incomplete_stream", "模型流未完整结束，不能标记为完成");
      status = "SUCCEEDED";
      return answer.toString();
    } finally {
      gate.release();
      Long in = null, out = null;
      var response = aggregate.get();
      if (response != null && response.getMetadata().getUsage() != null) {
        var usage = response.getMetadata().getUsage();
        in = usage.getPromptTokens() == null ? null : usage.getPromptTokens().longValue();
        out = usage.getCompletionTokens() == null ? null : usage.getCompletionTokens().longValue();
      }
      record(a, runId, "answer.stream", modelName, status, in, out, Json.now() - started);
    }
  }

  private void record(
      Actor a,
      String run,
      String purpose,
      String name,
      String status,
      Long in,
      Long out,
      long duration) {
    db.update(
        "insert into"
            + " model_call(id,tenant_id,shop_id,run_id,purpose,model_name,status,input_tokens,output_tokens,duration_ms,created_at)"
            + " values(?,?,?,?,?,?,?,?,?,?,?)",
        Json.id(),
        a.tenantId(),
        a.shopId(),
        run,
        purpose,
        name,
        status,
        in,
        out,
        duration,
        Json.now());
  }
}
