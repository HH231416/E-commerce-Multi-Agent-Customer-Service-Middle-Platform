package cn.ecommerce.support.knowledge;

import cn.ecommerce.support.agent.ModelGateway;
import cn.ecommerce.support.identity.Actor;
import cn.ecommerce.support.shared.*;
import com.google.gson.*;
import io.milvus.common.clientenum.FunctionType;
import io.milvus.v2.client.*;
import io.milvus.v2.common.*;
import io.milvus.v2.service.collection.request.*;
import io.milvus.v2.service.vector.request.*;
import io.milvus.v2.service.vector.request.data.*;
import io.milvus.v2.service.vector.request.ranker.RRFRanker;
import jakarta.annotation.PreDestroy;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "platform.knowledge.mode", havingValue = "milvus")
public class MilvusKnowledgeIndex {
  private final MilvusClientV2 client;
  private final ModelGateway model;
  private final int dimensions;

  public MilvusKnowledgeIndex(
      ModelGateway model,
      @Value("${platform.knowledge.milvus-uri}") String uri,
      @Value("${platform.knowledge.milvus-token:}") String token,
      @Value("${platform.knowledge.embedding-dimensions:1024}") int dimensions) {
    this.model = model;
    this.dimensions = dimensions;
    client =
        new MilvusClientV2(
            ConnectConfig.builder()
                .uri(uri)
                .token(token)
                .connectTimeoutMs(3000)
                .rpcDeadlineMs(5000)
                .build());
  }

  public void build(String name, List<KnowledgeService.Chunk> chunks, Actor actor) {
    var schema =
        CreateCollectionReq.CollectionSchema.builder()
            .enableDynamicField(false)
            .build()
            .addField(
                AddFieldReq.builder()
                    .fieldName("id")
                    .dataType(DataType.VarChar)
                    .maxLength(100)
                    .isPrimaryKey(true)
                    .autoID(false)
                    .build())
            .addField(
                AddFieldReq.builder()
                    .fieldName("text")
                    .dataType(DataType.VarChar)
                    .maxLength(16000)
                    .enableAnalyzer(true)
                    .analyzerParams(Map.of("tokenizer", Map.of("type", "jieba")))
                    .build())
            .addField(
                AddFieldReq.builder()
                    .fieldName("dense")
                    .dataType(DataType.FloatVector)
                    .dimension(dimensions)
                    .build())
            .addField(
                AddFieldReq.builder()
                    .fieldName("sparse")
                    .dataType(DataType.SparseFloatVector)
                    .build());
    for (String field : List.of("tenant", "shop", "visibility"))
      schema.addField(
          AddFieldReq.builder().fieldName(field).dataType(DataType.VarChar).maxLength(100).build());
    schema.addFunction(
        CreateCollectionReq.Function.builder()
            .name("bm25")
            .functionType(FunctionType.BM25)
            .inputFieldNames(List.of("text"))
            .outputFieldNames(List.of("sparse"))
            .build());
    var indexes =
        List.of(
            IndexParam.builder()
                .fieldName("dense")
                .indexType(IndexParam.IndexType.AUTOINDEX)
                .metricType(IndexParam.MetricType.COSINE)
                .build(),
            IndexParam.builder()
                .fieldName("sparse")
                .indexType(IndexParam.IndexType.SPARSE_INVERTED_INDEX)
                .metricType(IndexParam.MetricType.BM25)
                .build());
    client.createCollection(
        CreateCollectionReq.builder()
            .collectionName(name)
            .collectionSchema(schema)
            .indexParams(indexes)
            .build());
    List<JsonObject> rows = new ArrayList<>();
    for (var chunk : chunks) {
      float[] vector = model.embed(actor, chunk.content(), "knowledge.ingest");
      if (vector.length != dimensions) throw Problem.bad("Embedding 维度与索引配置不一致");
      JsonObject row = new JsonObject();
      row.addProperty("id", chunk.id());
      row.addProperty("text", chunk.content());
      row.addProperty("tenant", actor.tenantId());
      row.addProperty("shop", actor.shopId());
      row.addProperty("visibility", chunk.visibility());
      JsonArray dense = new JsonArray();
      for (float v : vector) dense.add(v);
      row.add("dense", dense);
      rows.add(row);
      if (rows.size() == 32) {
        client.insert(InsertReq.builder().collectionName(name).data(rows).build());
        rows = new ArrayList<>();
      }
    }
    if (!rows.isEmpty()) client.insert(InsertReq.builder().collectionName(name).data(rows).build());
    client.loadCollection(LoadCollectionReq.builder().collectionName(name).build());
  }

  public List<KnowledgeService.Evidence> search(
      String name,
      String query,
      List<KnowledgeService.Chunk> allowed,
      Actor actor,
      String release) {
    try {
      float[] vector = model.embed(actor, query, "knowledge.query");
      if (vector.length != dimensions) throw Problem.bad("Embedding 维度与索引不一致");
      String filter =
          "tenant == "
              + Json.write(actor.tenantId())
              + " and shop == "
              + Json.write(actor.shopId())
              + " and id in "
              + Json.write(allowed.stream().map(KnowledgeService.Chunk::id).toList());
      if (!actor.staff()) filter += " and visibility == \"PUBLIC\"";
      var dense =
          AnnSearchReq.builder()
              .vectorFieldName("dense")
              .vectors(List.of(new FloatVec(vector)))
              .metricType(IndexParam.MetricType.COSINE)
              .filter(filter)
              .topK(20)
              .build();
      var sparse =
          AnnSearchReq.builder()
              .vectorFieldName("sparse")
              .vectors(List.of(new EmbeddedText(query)))
              .metricType(IndexParam.MetricType.BM25)
              .filter(filter)
              .topK(20)
              .build();
      var response =
          client.hybridSearch(
              HybridSearchReq.builder()
                  .collectionName(name)
                  .searchRequests(List.of(dense, sparse))
                  .ranker(new RRFRanker(60))
                  .topK(10)
                  .consistencyLevel(ConsistencyLevel.STRONG)
                  .build());
      Map<String, KnowledgeService.Chunk> lookup = new HashMap<>();
      allowed.forEach(c -> lookup.put(c.id(), c));
      if (response.getSearchResults().isEmpty()) return List.of();
      return response.getSearchResults().getFirst().stream()
          .filter(r -> lookup.containsKey(r.getId().toString()))
          .map(
              r -> {
                var c = lookup.get(r.getId().toString());
                return new KnowledgeService.Evidence(
                    c.id(),
                    c.documentId(),
                    c.title(),
                    c.content(),
                    release,
                    r.getScore(),
                    "milvus-dense-bm25-rrf");
              })
          .limit(10)
          .toList();
    } catch (Problem ex) {
      throw ex;
    } catch (Exception ex) {
      throw new Problem(503, "retrieval_unavailable", "知识检索服务暂不可用，不能据此判断没有条款");
    }
  }

  @PreDestroy
  void close() {
    client.close();
  }
}
