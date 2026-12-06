package cn.ecommerce.support.identity;

import cn.ecommerce.support.shared.Db;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;

@Configuration
public class SecurityConfiguration {
  @Bean
  PasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder();
  }

  @Bean
  UserDetailsService users(Db db) {
    return username -> {
      var row =
          db.optional("select * from account where username=? and enabled=true", username)
              .orElseThrow(() -> new UsernameNotFoundException("账号不可用"));
      return User.withUsername(username)
          .password(Db.text(row, "passwordHash"))
          .roles(Db.text(row, "role"))
          .build();
    };
  }

  @Bean
  HttpSessionSecurityContextRepository contextRepository() {
    return new HttpSessionSecurityContextRepository();
  }

  @Bean
  HttpSessionCsrfTokenRepository csrfRepository() {
    return new HttpSessionCsrfTokenRepository();
  }

  @Bean
  SecurityFilterChain security(
      HttpSecurity http,
      HttpSessionSecurityContextRepository contexts,
      HttpSessionCsrfTokenRepository csrf)
      throws Exception {
    return http.securityContext(c -> c.securityContextRepository(contexts))
        .csrf(
            c ->
                c.csrfTokenRepository(csrf)
                    .ignoringRequestMatchers(
                        "/api/v1/integrations/callback", "/api/v1/mall/payments/callback"))
        .authorizeHttpRequests(
            a ->
                a.requestMatchers(
                        "/api/v1/health",
                        "/api/v1/auth/csrf",
                        "/api/v1/auth/login",
                        "/api/v1/integrations/callback",
                        "/api/v1/mall/payments/callback",
                        "/actuator/health")
                    .permitAll()
                    .requestMatchers("/actuator/**")
                    .hasRole("ADMIN")
                    .anyRequest()
                    .authenticated())
        .exceptionHandling(
            e ->
                e.authenticationEntryPoint(
                        (req, res, ex) -> {
                          res.setStatus(401);
                          res.setContentType("application/json;charset=UTF-8");
                          res.getWriter()
                              .write("{\"code\":\"unauthenticated\",\"detail\":\"请先登录\"}");
                        })
                    .accessDeniedHandler(
                        (req, res, ex) -> {
                          res.setStatus(403);
                          res.setContentType("application/json;charset=UTF-8");
                          res.getWriter()
                              .write("{\"code\":\"forbidden\",\"detail\":\"权限不足或安全令牌已过期，请刷新后重试\"}");
                        }))
        .formLogin(c -> c.disable())
        .httpBasic(c -> c.disable())
        .logout(c -> c.disable())
        .build();
  }
}
