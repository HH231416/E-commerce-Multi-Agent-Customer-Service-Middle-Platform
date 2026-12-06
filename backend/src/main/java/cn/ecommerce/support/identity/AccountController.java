package cn.ecommerce.support.identity;

import cn.ecommerce.support.shared.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/operations/accounts")
public class AccountController {
  private final Db db;
  private final IdentityService identity;
  private final PasswordEncoder passwords;

  public AccountController(Db db, IdentityService identity, PasswordEncoder passwords) {
    this.db = db;
    this.identity = identity;
    this.passwords = passwords;
  }

  public record Create(
      @NotBlank @Pattern(regexp = "[A-Za-z0-9_.-]{3,60}") String username,
      @NotBlank @Size(min = 12, max = 100) String password,
      @NotBlank @Size(max = 100) String displayName,
      @NotBlank String role) {}

  @PostMapping
  @Transactional
  Object create(@Valid @RequestBody Create body) {
    Actor a = identity.admin();
    if (!Set.of("CUSTOMER", "SUPPORT", "ADMIN").contains(body.role())) throw Problem.bad("无效账号角色");
    String id = Json.id();
    db.update(
        "insert into account(id,tenant_id,shop_id,username,password_hash,display_name,role)"
            + " values(?,?,?,?,?,?,?)",
        id,
        a.tenantId(),
        a.shopId(),
        body.username(),
        passwords.encode(body.password()),
        body.displayName(),
        body.role());
    db.update(
        "insert into shop_membership(account_id,tenant_id,shop_id,role) values(?,?,?,?)",
        id,
        a.tenantId(),
        a.shopId(),
        body.role());
    db.audit(a.tenantId(), a.id(), "account.created", id, Map.of("role", body.role()));
    return Map.of("id", id);
  }
}
