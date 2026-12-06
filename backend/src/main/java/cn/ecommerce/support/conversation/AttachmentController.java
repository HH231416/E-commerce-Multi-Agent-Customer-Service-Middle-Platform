package cn.ecommerce.support.conversation;

import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/conversations/{conversationId}/attachments")
public class AttachmentController {
  private final IdentityService identity;
  private final Db db;
  private final Path storage;
  private final TransactionTemplate transactions;

  public AttachmentController(
      IdentityService identity,
      Db db,
      @Value("${platform.knowledge.storage-path}") String storage,
      TransactionTemplate transactions) {
    this.identity = identity;
    this.db = db;
    this.storage = Path.of(storage).toAbsolutePath().normalize().resolve("attachments");
    this.transactions = transactions;
  }

  @PostMapping
  Object upload(@PathVariable String conversationId, @RequestParam MultipartFile file)
      throws Exception {
    Actor a = identity.current();
    identity.conversation(a, conversationId, false);
    if (file.isEmpty() || file.getSize() > 5 * 1024 * 1024) throw Problem.bad("附件须小于 5MB");
    byte[] bytes = file.getBytes();
    String type;
    if (bytes.length >= 4
        && bytes[0] == (byte) 0x89
        && bytes[1] == 'P'
        && bytes[2] == 'N'
        && bytes[3] == 'G') type = "image/png";
    else if (bytes.length >= 3
        && bytes[0] == (byte) 0xff
        && bytes[1] == (byte) 0xd8
        && bytes[2] == (byte) 0xff) type = "image/jpeg";
    else if (bytes.length >= 5
        && new String(bytes, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-"))
      type = "application/pdf";
    else throw Problem.bad("附件仅支持 PNG、JPEG 图片或 PDF");
    String id = Json.id(), key = Json.id();
    String original =
        Objects.toString(file.getOriginalFilename(), "附件").replaceAll("[\\r\\n/\\\\]", "_");
    if (original.length() > 200) original = original.substring(original.length() - 200);
    Path target = storage.resolve(key).normalize();
    if (!target.startsWith(storage)) throw Problem.bad("附件路径无效");
    Files.createDirectories(storage);
    Files.write(target, bytes, StandardOpenOption.CREATE_NEW);
    String name = original;
    try {
      return transactions.execute(
          status -> {
            var c = identity.conversation(a, conversationId, true);
            if (c.get("mode").equals("CLOSED")) throw Problem.conflict("会话已结束");
            if (db.count(
                    "select count(*) from conversation_attachment where conversation_id=?",
                    conversationId)
                >= 20) throw Problem.conflict("当前会话附件已达上限");
            db.update(
                "insert into"
                    + " conversation_attachment(id,tenant_id,shop_id,conversation_id,actor_id,original_name,media_type,size_bytes,storage_key,created_at)"
                    + " values(?,?,?,?,?,?,?,?,?,?)",
                id,
                a.tenantId(),
                a.shopId(),
                conversationId,
                a.id(),
                name,
                type,
                bytes.length,
                key,
                Json.now());
            db.audit(
                a.tenantId(),
                a.id(),
                "attachment.uploaded",
                id,
                Map.of("size", bytes.length, "type", type));
            return Map.of(
                "id", id, "originalName", name, "mediaType", type, "sizeBytes", bytes.length);
          });
    } catch (RuntimeException ex) {
      Files.deleteIfExists(target);
      throw ex;
    }
  }

  @GetMapping("/{id}")
  ResponseEntity<FileSystemResource> download(
      @PathVariable String conversationId, @PathVariable String id, HttpServletResponse response) {
    Actor a = identity.current();
    identity.conversation(a, conversationId, false);
    var row =
        db.one(
            "select * from conversation_attachment where id=? and conversation_id=? and tenant_id=?"
                + " and shop_id=?",
            id,
            conversationId,
            a.tenantId(),
            a.shopId());
    Path target = storage.resolve(Db.text(row, "storageKey")).normalize();
    if (!target.startsWith(storage) || !Files.isRegularFile(target)) throw Problem.missing();
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(Db.text(row, "mediaType")))
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment()
                .filename(Db.text(row, "originalName"), StandardCharsets.UTF_8)
                .build()
                .toString())
        .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
        .header("X-Content-Type-Options", "nosniff")
        .body(new FileSystemResource(target));
  }
}
