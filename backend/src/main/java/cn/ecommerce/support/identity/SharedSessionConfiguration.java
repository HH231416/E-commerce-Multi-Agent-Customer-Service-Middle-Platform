package cn.ecommerce.support.identity;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.session.data.redis.config.annotation.web.http.EnableRedisHttpSession;
import org.springframework.session.web.http.DefaultCookieSerializer;

@Configuration
@ConditionalOnProperty(name = "platform.redis-enabled", havingValue = "true")
@EnableRedisHttpSession(maxInactiveIntervalInSeconds = 21600, redisNamespace = "support:sessions")
public class SharedSessionConfiguration {
  @Bean
  DefaultCookieSerializer cookieSerializer(
      @Value("${server.servlet.session.cookie.secure:false}") boolean secure) {
    var cookie = new DefaultCookieSerializer();
    cookie.setCookieName("SUPPORT_SESSION");
    cookie.setUseHttpOnlyCookie(true);
    cookie.setUseSecureCookie(secure);
    cookie.setSameSite("Lax");
    return cookie;
  }
}
