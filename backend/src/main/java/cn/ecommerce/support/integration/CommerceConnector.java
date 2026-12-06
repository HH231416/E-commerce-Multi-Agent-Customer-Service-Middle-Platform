package cn.ecommerce.support.integration;

import cn.ecommerce.support.identity.Actor;
import cn.ecommerce.support.shared.*;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** OMS 防腐层。所有请求携带受信上下文，交易域仍须核验归属、金额及幂等。 */
@Component
public class CommerceConnector {
  private final String mode, base, token;
  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(2))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();

  public CommerceConnector(
      @Value("${platform.commerce.mode:local}") String mode,
      @Value("${platform.commerce.base-url:}") String base,
      @Value("${platform.commerce.token:}") String token) {
    this.mode = mode;
    this.base = base.replaceAll("/+$", "");
    this.token = token;
    if (!Set.of("local", "http").contains(mode)) throw new IllegalStateException("未知交易连接器模式");
    if (mode.equals("http") && (base.isBlank() || token.isBlank()))
      throw new IllegalStateException("HTTP 交易连接器需要 COMMERCE_BASE_URL 与 COMMERCE_TOKEN");
    if (mode.equals("http") && !Set.of("http", "https").contains(URI.create(base).getScheme()))
      throw new IllegalStateException("交易连接器只支持 HTTP(S)");
  }

  public boolean remote() {
    return mode.equals("http");
  }

  public Map<String, Object> get(Actor actor, String path) {
    return request("GET", path, actor.tenantId(), actor.shopId(), actor.id(), null, null);
  }

  public Map<String, Object> quote(
      Actor a, String order, String operation, List<Map<String, Object>> items) {
    return request(
        "POST",
        "/orders/" + encode(order) + "/aftersale-quotes",
        a.tenantId(),
        a.shopId(),
        a.id(),
        Map.of("operation", operation, "items", items),
        null);
  }

  public Map<String, Object> execute(Map<String, Object> command, List<Map<String, Object>> items) {
    return request(
        "POST",
        "/aftersale-commands",
        Db.text(command, "tenantId"),
        Db.text(command, "shopId"),
        Db.text(command, "customerId"),
        Map.of(
            "externalId",
            command.get("externalId"),
            "orderId",
            command.get("orderId"),
            "operation",
            command.get("operation"),
            "amountMinor",
            command.get("amountMinor"),
            "currency",
            command.get("currency"),
            "items",
            items,
            "quoteId",
            Db.text(command, "quoteId")),
        Db.text(command, "externalId"));
  }

  public Map<String, Object> status(Map<String, Object> command) {
    return request(
        "GET",
        "/aftersale-commands/" + encode(Db.text(command, "externalId")),
        Db.text(command, "tenantId"),
        Db.text(command, "shopId"),
        Db.text(command, "customerId"),
        null,
        null);
  }

  public Map<String, Object> request(
      String method,
      String path,
      String tenant,
      String shop,
      String actor,
      Object payload,
      String key) {
    if (!remote()) throw new Problem(503, "connector_disabled", "未启用远程交易连接器");
    var builder =
        HttpRequest.newBuilder(URI.create(base + path))
            .timeout(Duration.ofSeconds(5))
            .header("Authorization", "Bearer " + token)
            .header("X-Tenant-Id", tenant)
            .header("X-Shop-Id", shop)
            .header("X-Actor-Id", actor)
            .header("Accept", "application/json");
    if (key != null) builder.header("Idempotency-Key", key);
    if (payload == null) builder.GET();
    else
      builder
          .header("Content-Type", "application/json")
          .method(method, HttpRequest.BodyPublishers.ofString(Json.write(payload)));
    try {
      var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
      int status = response.statusCode();
      if (status == 404 || status == 403) throw Problem.missing();
      if (status == 409 || status == 422) throw Problem.conflict("交易系统拒绝当前操作，请重新核验订单与报价");
      if (status < 200 || status >= 300) throw new Problem(503, "commerce_unavailable", "交易系统暂不可用");
      return Json.map(response.body());
    } catch (Problem ex) {
      throw ex;
    } catch (Exception ex) {
      if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
      throw new Problem(503, "commerce_outcome_unknown", "交易系统连接失败，写操作必须查询原业务号确定结果");
    }
  }

  public static String encode(String value) {
    return URLEncoder.encode(value, java.nio.charset.StandardCharsets.UTF_8);
  }

  public static long integer(Map<String, Object> row, String field) {
    try {
      if (!(row.get(field) instanceof Number value)) throw new ArithmeticException();
      return new java.math.BigDecimal(value.toString()).longValueExact();
    } catch (ArithmeticException | NumberFormatException ex) {
      throw new Problem(502, "invalid_commerce_response", "交易响应字段必须为整数：" + field);
    }
  }
}
