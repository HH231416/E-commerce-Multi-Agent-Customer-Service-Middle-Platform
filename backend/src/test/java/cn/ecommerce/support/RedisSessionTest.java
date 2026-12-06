package cn.ecommerce.support;

import static org.junit.jupiter.api.Assertions.*;

import cn.ecommerce.support.shared.Json;
import java.net.*;
import java.net.http.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.datasource.url=jdbc:h2:mem:redis-session;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
      "platform.workers-enabled=false",
      "platform.sandbox-password=Session-local-test!",
      "platform.redis-enabled=true",
      "spring.data.redis.url=${TEST_REDIS_URL:redis://127.0.0.1:16385}"
    })
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "TEST_REDIS_URL", matches = ".+")
class RedisSessionTest {
  @LocalServerPort int port;

  @Test
  void redisPersistsAuthenticatedSessionAndLogoutRevokesIt() throws Exception {
    var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    var client = HttpClient.newBuilder().cookieHandler(cookies).build();
    String base = "http://127.0.0.1:" + port + "/api/v1/auth";
    String token =
        Json.map(
                client
                    .send(
                        HttpRequest.newBuilder(URI.create(base + "/csrf")).GET().build(),
                        HttpResponse.BodyHandlers.ofString())
                    .body())
            .get("token")
            .toString();
    var login =
        client.send(
            HttpRequest.newBuilder(URI.create(base + "/login"))
                .header("Content-Type", "application/json")
                .header("X-CSRF-TOKEN", token)
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        Json.write(Map.of("username", "buyer", "password", "Session-local-test!"))))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, login.statusCode(), login.body());
    assertTrue(
        cookies.getCookieStore().getCookies().stream()
            .anyMatch(c -> c.getName().equals("SUPPORT_SESSION") && c.isHttpOnly()));
    assertEquals(
        200,
        client
            .send(
                HttpRequest.newBuilder(URI.create(base + "/me")).GET().build(),
                HttpResponse.BodyHandlers.ofString())
            .statusCode());
    token =
        Json.map(
                client
                    .send(
                        HttpRequest.newBuilder(URI.create(base + "/csrf")).GET().build(),
                        HttpResponse.BodyHandlers.ofString())
                    .body())
            .get("token")
            .toString();
    assertEquals(
        200,
        client
            .send(
                HttpRequest.newBuilder(URI.create(base + "/logout"))
                    .header("X-CSRF-TOKEN", token)
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build(),
                HttpResponse.BodyHandlers.ofString())
            .statusCode());
    assertEquals(
        401,
        client
            .send(
                HttpRequest.newBuilder(URI.create(base + "/me")).GET().build(),
                HttpResponse.BodyHandlers.ofString())
            .statusCode());
  }
}
