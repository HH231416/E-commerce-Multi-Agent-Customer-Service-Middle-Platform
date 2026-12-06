package cn.ecommerce.support.conversation;

import cn.ecommerce.support.identity.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/conversations")
public class ConversationController {
  private final ConversationService service;
  private final IdentityService identity;

  public ConversationController(ConversationService service, IdentityService identity) {
    this.service = service;
    this.identity = identity;
  }

  public record Create(@NotBlank @Size(max = 160) String title) {}

  public record Send(
      @NotBlank @Size(max = 4000) String content,
      @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,100}") String clientMessageKey) {}

  @GetMapping
  Object list() {
    return service.list(identity.current());
  }

  @PostMapping
  Object create(@Valid @RequestBody Create body) {
    return service.create(identity.current(), body.title());
  }

  @GetMapping("/{id}")
  Object detail(@PathVariable String id) {
    return service.detail(identity.current(), id);
  }

  @PostMapping("/{id}/messages")
  Object send(@PathVariable String id, @Valid @RequestBody Send body) {
    return service.send(identity.current(), id, body.content(), body.clientMessageKey());
  }
}
