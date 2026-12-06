package cn.ecommerce.support.identity;

import cn.ecommerce.support.shared.*;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
  private final IdentityService identity;
  private final HttpSessionSecurityContextRepository contexts;
  private final HttpSessionCsrfTokenRepository csrf;
  private final Map<String, Attempts> attempts = new ConcurrentHashMap<>();

  private record Attempts(long since, int count) {}

  public record Login(
      @NotBlank @Size(max = 120) String username, @NotBlank @Size(max = 128) String password) {}

  public AuthController(
      IdentityService identity,
      HttpSessionSecurityContextRepository contexts,
      HttpSessionCsrfTokenRepository csrf) {
    this.identity = identity;
    this.contexts = contexts;
    this.csrf = csrf;
  }

  @GetMapping("/csrf")
  Map<String, String> csrf(CsrfToken token) {
    return Map.of("token", token.getToken(), "headerName", token.getHeaderName());
  }

  @PostMapping("/login")
  Actor login(
      @Valid @RequestBody Login body, HttpServletRequest request, HttpServletResponse response) {
    String key = request.getRemoteAddr() + ":" + body.username();
    long now = Json.now();
    attempts.entrySet().removeIf(e -> now - e.getValue().since() > 300_000);
    if (attempts.size() > 10_000) throw new Problem(429, "login_limited", "登录繁忙，请稍后重试");
    Attempts state =
        attempts.compute(
            key,
            (k, v) -> v == null ? new Attempts(now, 1) : new Attempts(v.since(), v.count() + 1));
    if (state.count() > 10) throw new Problem(429, "login_limited", "登录尝试过多，请五分钟后重试");
    Actor actor = identity.authenticate(body.username(), body.password());
    request.getSession(true);
    request.changeSessionId();
    request.getSession().setAttribute("activeShop", actor.shopId());
    var context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(
        UsernamePasswordAuthenticationToken.authenticated(
            actor.username(), null, List.of(new SimpleGrantedAuthority("ROLE_" + actor.role()))));
    SecurityContextHolder.setContext(context);
    contexts.saveContext(context, request, response);
    csrf.saveToken(null, request, response);
    attempts.remove(key);
    return actor;
  }

  @GetMapping("/me")
  Actor me() {
    return identity.current();
  }

  @GetMapping("/shops")
  Object shops() {
    return identity.shops(identity.current());
  }

  public record SwitchShop(@NotBlank String shopId) {}

  @PostMapping("/shop")
  Actor shop(@Valid @RequestBody SwitchShop body, HttpServletRequest request) {
    Actor actor = identity.inShop(identity.current(), body.shopId());
    request.getSession().setAttribute("activeShop", actor.shopId());
    return actor;
  }

  @PostMapping("/logout")
  Map<String, Boolean> logout(HttpServletRequest request, HttpServletResponse response) {
    var session = request.getSession(false);
    if (session != null) session.invalidate();
    SecurityContextHolder.clearContext();
    csrf.saveToken(null, request, response);
    return Map.of("ok", true);
  }
}
