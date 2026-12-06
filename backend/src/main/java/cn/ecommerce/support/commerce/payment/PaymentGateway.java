package cn.ecommerce.support.commerce.payment;

import cn.ecommerce.support.shared.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** 商户支付网关协议适配。HTTP 模式须连接实现本协议的商户网关，不等同已接入某支付机构。 */
@Component
public class PaymentGateway {
  private final String mode, base, secret, merchant;
  private final HttpClient client =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(3))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();

  public PaymentGateway(
      @Value("${platform.payment.mode:sandbox}") String mode,
      @Value("${platform.payment.base-url:}") String base,
      @Value("${platform.payment.secret:}") String secret,
      @Value("${platform.payment.merchant-id:}") String merchant,
      Environment environment) {
    if (!Set.of("sandbox", "http", "disabled").contains(mode))
      throw new IllegalArgumentException("支付模式无效");
    if (mode.equals("sandbox") && !environment.matchesProfiles("sandbox", "test"))
      mode = "disabled";
    if (mode.equals("http")) {
      URI uri = URI.create(base);
      if (uri.getHost() == null
          || uri.getUserInfo() != null
          || uri.getQuery() != null
          || uri.getFragment() != null
          || (!uri.getScheme().equals("https")
              && !(uri.getScheme().equals("http")
                  && Set.of("localhost", "127.0.0.1").contains(uri.getHost()))))
        throw new IllegalArgumentException("支付网关必须使用HTTPS；本地协议测试可用HTTP");
      if (secret.length() < 32 || merchant.isBlank())
        throw new IllegalArgumentException("支付网关需要商户号及至少32位签名密钥");
    }
    this.mode = mode;
    this.base = base.replaceAll("/+$", "");
    this.secret = secret;
    this.merchant = merchant;
  }

  public String mode() {
    return mode;
  }

  public String merchant() {
    return merchant;
  }

  public Map<String, Object> request(
      String operation, Map<String, Object> payment, Map<String, Object> refund) {
    if (!mode.equals("http")) throw new Problem(503, "payment_unavailable", "正式支付渠道未配置");
    String id = Db.text(payment, "id");
    var body = new LinkedHashMap<String, Object>();
    body.put("merchantId", merchant);
    body.put("paymentId", id);
    body.put("orderId", payment.get("orderId"));
    body.put("amountMinor", payment.get("amountMinor"));
    body.put("currency", payment.get("currency"));
    String path = "/payments/" + id + "/" + operation;
    if (refund != null) {
      body.put("refundId", refund.get("id"));
      body.put("refundAmountMinor", refund.get("amountMinor"));
      path = "/refunds/" + refund.get("id") + "/" + operation;
    }
    String payload = Json.write(body), stamp = Long.toString(Json.now());
    try {
      var response =
          client.send(
              HttpRequest.newBuilder(URI.create(base + path))
                  .timeout(Duration.ofSeconds(8))
                  .header("Content-Type", "application/json")
                  .header("Idempotency-Key", refund == null ? id : Db.text(refund, "id"))
                  .header("X-Payment-Timestamp", stamp)
                  .header("X-Payment-Signature", sign(stamp + "." + payload))
                  .POST(HttpRequest.BodyPublishers.ofString(payload))
                  .build(),
              HttpResponse.BodyHandlers.ofInputStream());
      byte[] bytes;
      try (var stream = response.body()) {
        bytes = stream.readNBytes(65537);
      }
      if (bytes.length > 65536) throw Problem.conflict("支付渠道响应过大");
      String raw = new String(bytes, StandardCharsets.UTF_8);
      if (response.statusCode() < 200 || response.statusCode() >= 300)
        throw new Problem(502, "payment_gateway_unavailable", "支付渠道暂未返回可确认结果");
      verify(
          response.headers().firstValue("X-Payment-Timestamp").orElse(""),
          response.headers().firstValue("X-Payment-Signature").orElse(""),
          raw);
      return Json.map(raw);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new Problem(502, "payment_unknown", "支付结果未知，请查询原交易");
    } catch (java.io.IOException e) {
      throw new Problem(502, "payment_unknown", "支付网络结果未知，请查询原交易");
    }
  }

  public void verify(String stamp, String signature, String body) {
    if (!mode.equals("http")) throw new Problem(403, "payment_callback_disabled", "当前不接收外部支付通知");
    try {
      long time = Long.parseLong(stamp);
      if (time < Json.now() - 300_000 || time > Json.now() + 300_000)
        throw new IllegalArgumentException();
    } catch (Exception e) {
      throw new Problem(401, "invalid_payment_signature", "支付签名时间无效");
    }
    if (!MessageDigest.isEqual(
        sign(stamp + "." + body).getBytes(StandardCharsets.UTF_8),
        signature.getBytes(StandardCharsets.UTF_8)))
      throw new Problem(401, "invalid_payment_signature", "支付通知签名无效");
  }

  public String sign(String value) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
