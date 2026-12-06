package cn.ecommerce.support.knowledge;

import cn.ecommerce.support.aftersale.CommandService;
import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import java.util.*;
import java.util.regex.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KnowledgeService {
  public record Evidence(
      String id,
      String documentId,
      String title,
      String content,
      String releaseId,
      double score,
      String method) {}

  private final Db db;
  private final RerankService rerank;
  private final String mode;
  private final ObjectProvider<MilvusKnowledgeIndex> milvus;

  public KnowledgeService(
      Db db,
      RerankService rerank,
      @Value("${platform.knowledge.mode:local}") String mode,
      ObjectProvider<MilvusKnowledgeIndex> milvus) {
    this.db = db;
    this.rerank = rerank;
    this.mode = mode;
    this.milvus = milvus;
  }

  public String mode() {
    return mode;
  }

  public String active(Actor a) {
    return db.optional(
            "select release_id from knowledge_active where tenant_id=? and shop_id=?",
            a.tenantId(),
            a.shopId())
        .map(r -> Db.text(r, "releaseId"))
        .orElse("");
  }

  public List<Map<String, Object>> documents(Actor a) {
    return db.list(
        "select id,title,visibility,status,effective_from,effective_to,checksum,created_at from"
            + " knowledge_document where tenant_id=? and shop_id=? order by created_at desc",
        a.tenantId(),
        a.shopId());
  }

  @Transactional
  public Map<String, Object> create(
      Actor a,
      String title,
      String content,
      String visibility,
      long from,
      long to,
      String storageKey) {
    if (!a.staff()) throw new Problem(403, "forbidden", "需要知识维护权限");
    if (!Set.of("PUBLIC", "INTERNAL").contains(visibility)
        || from >= to
        || content.isBlank()
        || content.length() > 200000) throw Problem.bad("知识范围、时间或正文无效");
    String id = Json.id();
    db.update(
        "insert into"
            + " knowledge_document(id,tenant_id,shop_id,title,content,visibility,status,effective_from,effective_to,checksum,storage_key,created_by,created_at)"
            + " values(?,?,?,?,?,?,'PENDING',?,?,?,?,?,?)",
        id,
        a.tenantId(),
        a.shopId(),
        title,
        content,
        visibility,
        from,
        to,
        CommandService.hash(content),
        storageKey,
        a.id(),
        Json.now());
    db.audit(a.tenantId(), a.id(), "knowledge.created", id, Map.of("visibility", visibility));
    return db.one("select * from knowledge_document where id=?", id);
  }

  @Transactional
  public void status(Actor a, String id, String status) {
    if (!a.admin()) throw new Problem(403, "forbidden", "需要知识审核权限");
    var d =
        db.one(
            "select * from knowledge_document where id=? and tenant_id=? and shop_id=? for update",
            id,
            a.tenantId(),
            a.shopId());
    if (!Set.of("APPROVED", "REJECTED", "WITHDRAWN").contains(status)) throw Problem.bad("无效知识状态");
    if (status.equals("APPROVED") && !d.get("status").equals("PENDING"))
      throw Problem.conflict("只能审核待审核文档");
    db.update("update knowledge_document set status=? where id=?", status, id);
    db.audit(a.tenantId(), a.id(), "knowledge." + status, id, Map.of());
  }

  public Map<String, Object> build(Actor a) {
    if (!a.admin()) throw new Problem(403, "forbidden", "需要知识发布权限");
    var documents =
        db.list(
            "select * from knowledge_document where tenant_id=? and shop_id=? and"
                + " status='APPROVED'",
            a.tenantId(),
            a.shopId());
    if (documents.isEmpty()) throw Problem.conflict("没有已审核文档可用于发布");
    String id = Json.id(), index = "support_" + id.replace("-", "");
    db.update(
        "insert into"
            + " knowledge_release(id,tenant_id,shop_id,status,index_name,document_ids,created_at)"
            + " values(?,?,?,'BUILDING',?,?,?)",
        id,
        a.tenantId(),
        a.shopId(),
        mode.equals("milvus") ? index : "local",
        Json.write(documents.stream().map(d -> d.get("id")).toList()),
        Json.now());
    try {
      if (mode.equals("milvus")) milvus.getObject().build(index, chunks(documents), a);
      db.update("update knowledge_release set status='READY' where id=?", id);
      db.audit(a.tenantId(), a.id(), "knowledge.release_built", id, Map.of("mode", mode));
    } catch (Exception ex) {
      db.update("update knowledge_release set status='FAILED' where id=?", id);
      throw new Problem(503, "index_build_failed", "知识索引构建失败，旧活跃版本保持不变");
    }
    return db.one("select * from knowledge_release where id=?", id);
  }

  @Transactional
  public Map<String, Object> activate(Actor a, String id, int expectedVersion) {
    if (!a.admin()) throw new Problem(403, "forbidden", "需要知识发布权限");
    db.one("select id from shop where id=? and tenant_id=? for update", a.shopId(), a.tenantId());
    var release =
        db.one(
            "select * from knowledge_release where id=? and tenant_id=? and shop_id=? and"
                + " status='READY'",
            id,
            a.tenantId(),
            a.shopId());
    var current = db.optional("select * from knowledge_active where shop_id=?", a.shopId());
    if (current.isPresent()) {
      if (Db.number(current.get(), "version") != expectedVersion)
        throw Problem.conflict("活跃版本已被其他人修改，请刷新");
      db.update(
          "update knowledge_active set release_id=?,version=version+1 where shop_id=?",
          id,
          a.shopId());
    } else {
      if (expectedVersion != 0) throw Problem.conflict("当前还没有活跃版本");
      db.update(
          "insert into knowledge_active(shop_id,tenant_id,release_id,version) values(?,?,?,1)",
          a.shopId(),
          a.tenantId(),
          id);
    }
    db.audit(
        a.tenantId(),
        a.id(),
        "knowledge.activated",
        id,
        Map.of("expectedVersion", expectedVersion));
    return release;
  }

  public Map<String, Object> releases(Actor a) {
    return Map.of(
        "items",
        db.list(
            "select * from knowledge_release where tenant_id=? and shop_id=? order by created_at"
                + " desc",
            a.tenantId(),
            a.shopId()),
        "active",
        db.optional(
                "select * from knowledge_active where shop_id=? and tenant_id=?",
                a.shopId(),
                a.tenantId())
            .orElse(Map.of()),
        "mode",
        mode);
  }

  public List<Evidence> search(Actor a, String query, String requestedRelease) {
    String release = requestedRelease == null ? active(a) : requestedRelease;
    if (release.isBlank()) return List.of();
    var r =
        db.one(
            "select * from knowledge_release where id=? and tenant_id=? and shop_id=? and"
                + " status='READY'",
            release,
            a.tenantId(),
            a.shopId());
    @SuppressWarnings("unchecked")
    List<String> ids = Json.read(Db.text(r, "documentIds"), List.class);
    // 实时再校验文档状态和范围，撤回即刻生效，不等待索引与缓存更新。
    List<Map<String, Object>> docs =
        db
            .list(
                "select * from knowledge_document where tenant_id=? and shop_id=? and"
                    + " status='APPROVED' and effective_from<=? and effective_to>?"
                    + (a.staff() ? "" : " and visibility='PUBLIC'"),
                a.tenantId(),
                a.shopId(),
                Json.now(),
                Json.now())
            .stream()
            .filter(d -> ids.contains(d.get("id")))
            .toList();
    var chunks = chunks(docs);
    if (chunks.isEmpty()) return List.of();
    if (mode.equals("milvus"))
      return rerank.rank(
          a, query, milvus.getObject().search(Db.text(r, "indexName"), query, chunks, a, release));
    var q = terms(query);
    if (q.isEmpty()) return List.of();
    double avg = chunks.stream().mapToInt(c -> terms(c.content()).size()).average().orElse(1);
    var candidates =
        chunks.stream()
            .map(
                c -> {
                  List<String> tokens = terms(c.content());
                  double score = 0;
                  for (String term : new HashSet<>(q)) {
                    long df =
                        chunks.stream().filter(x -> terms(x.content()).contains(term)).count();
                    long tf = tokens.stream().filter(term::equals).count();
                    if (tf > 0)
                      score +=
                          Math.log(1 + (chunks.size() - df + 0.5) / (df + 0.5))
                              * tf
                              * 2.2
                              / (tf + 1.2 * (0.25 + 0.75 * tokens.size() / avg));
                  }
                  return new Evidence(
                      c.id(), c.documentId(), c.title(), c.content(), release, score, "local-bm25");
                })
            .filter(e -> e.score() > 0.1)
            .sorted(Comparator.comparingDouble(Evidence::score).reversed())
            .limit(10)
            .toList();
    return rerank.rank(a, query, candidates);
  }

  public record Chunk(
      String id,
      String documentId,
      String title,
      String content,
      String visibility,
      long from,
      long to) {}

  static List<Chunk> chunks(List<Map<String, Object>> docs) {
    List<Chunk> result = new ArrayList<>();
    for (var d : docs) {
      String text = Db.text(d, "content");
      for (int start = 0, n = 0; start < text.length(); n++, start += 750) {
        int end = Math.min(start + 900, text.length());
        result.add(
            new Chunk(
                Db.text(d, "id") + "_" + n,
                Db.text(d, "id"),
                Db.text(d, "title"),
                text.substring(start, end),
                Db.text(d, "visibility"),
                Db.number(d, "effectiveFrom"),
                Db.number(d, "effectiveTo")));
        if (end == text.length()) break;
      }
    }
    return result;
  }

  static List<String> terms(String value) {
    List<String> out = new ArrayList<>();
    var matcher =
        Pattern.compile("[a-z0-9]+|[\\p{IsHan}]+", Pattern.CASE_INSENSITIVE)
            .matcher(value.toLowerCase(Locale.ROOT));
    while (matcher.find()) {
      String v = matcher.group();
      if (v.charAt(0) > 127) {
        for (int i = 0; i < v.length(); i++) {
          out.add(v.substring(i, i + 1));
          if (i + 1 < v.length()) out.add(v.substring(i, i + 2));
        }
      } else out.add(v);
    }
    return out;
  }
}
