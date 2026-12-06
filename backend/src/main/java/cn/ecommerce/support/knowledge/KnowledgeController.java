package cn.ecommerce.support.knowledge;

import cn.ecommerce.support.identity.*;
import cn.ecommerce.support.shared.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.io.ByteArrayInputStream;
import java.nio.file.*;
import java.util.*;
import org.apache.tika.Tika;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/knowledge")
public class KnowledgeController {
  private final KnowledgeService service;
  private final IdentityService identity;
  private final Path storage;

  public KnowledgeController(
      KnowledgeService service,
      IdentityService identity,
      @Value("${platform.knowledge.storage-path}") String storage) {
    this.service = service;
    this.identity = identity;
    this.storage = Path.of(storage).toAbsolutePath().normalize();
  }

  public record Document(
      @NotBlank @Size(max = 200) String title,
      @NotBlank @Size(max = 200000) String content,
      @NotBlank String visibility,
      long effectiveFrom,
      long effectiveTo) {}

  public record Status(@NotBlank String status) {}

  public record Activate(@Min(0) int expectedVersion) {}

  public record Query(@NotBlank @Size(max = 2000) String query) {}

  @GetMapping("/documents")
  Object documents() {
    return service.documents(identity.staff());
  }

  @PostMapping("/documents")
  Object create(@Valid @RequestBody Document body) {
    return service.create(
        identity.staff(),
        body.title(),
        body.content(),
        body.visibility(),
        body.effectiveFrom(),
        body.effectiveTo(),
        null);
  }

  @PostMapping("/documents/upload")
  Object upload(
      @RequestParam MultipartFile file, @RequestParam(defaultValue = "PUBLIC") String visibility)
      throws Exception {
    Actor a = identity.staff();
    String original = Objects.toString(file.getOriginalFilename(), "");
    String extension =
        original.contains(".")
            ? original.substring(original.lastIndexOf('.')).toLowerCase(Locale.ROOT)
            : "";
    if (!Set.of(".md", ".txt", ".pdf", ".docx").contains(extension)
        || file.isEmpty()
        || file.getSize() > 5 * 1024 * 1024)
      throw Problem.bad("仅支持不超过 5MB 的 Markdown、TXT、PDF、DOCX");
    byte[] bytes = file.getBytes();
    Tika tika = new Tika();
    tika.setMaxStringLength(200000);
    String content = tika.parseToString(new ByteArrayInputStream(bytes));
    if (content.isBlank()) throw Problem.bad("未提取到文字；扫描件需先完成 OCR");
    String key = Json.id() + extension;
    Path target = storage.resolve(key).normalize();
    if (!target.startsWith(storage)) throw Problem.bad("无效存储路径");
    Files.createDirectories(storage);
    Files.write(target, bytes, StandardOpenOption.CREATE_NEW);
    return service.create(
        a,
        original.substring(Math.max(0, original.lastIndexOf('/') + 1)),
        content,
        visibility,
        0L,
        4102444800000L,
        key);
  }

  @PostMapping("/documents/{id}/status")
  Object status(@PathVariable String id, @Valid @RequestBody Status body) {
    service.status(identity.admin(), id, body.status());
    return Map.of("ok", true);
  }

  @GetMapping("/releases")
  Object releases() {
    return service.releases(identity.staff());
  }

  @PostMapping("/releases")
  Object build() {
    return service.build(identity.admin());
  }

  @PostMapping("/releases/{id}/activate")
  Object activate(@PathVariable String id, @Valid @RequestBody Activate body) {
    return service.activate(identity.admin(), id, body.expectedVersion());
  }

  @PostMapping("/search")
  Object search(@Valid @RequestBody Query body) {
    Actor a = identity.current();
    return Map.of(
        "evidence",
        service.search(a, body.query(), null),
        "releaseId",
        service.active(a),
        "mode",
        service.mode());
  }
}
