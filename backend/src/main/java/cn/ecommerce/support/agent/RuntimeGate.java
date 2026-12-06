package cn.ecommerce.support.agent;

import cn.ecommerce.support.identity.Actor;
import cn.ecommerce.support.shared.*;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
public class RuntimeGate {
  private final Semaphore slots = new Semaphore(4);
  private final StringRedisTemplate redis;
  private final boolean enabled;
  private static final DefaultRedisScript<Long> LIMIT =
      new DefaultRedisScript<>(
          "local n=redis.call('INCR',KEYS[1]); if n==1 then redis.call('EXPIRE',KEYS[1],60) end;"
              + " return n",
          Long.class);

  public RuntimeGate(
      StringRedisTemplate redis, @Value("${platform.redis-enabled:false}") boolean enabled) {
    this.redis = redis;
    this.enabled = enabled;
  }

  public void acquire(Actor a) {
    if (enabled) {
      try {
        Long n = redis.execute(LIMIT, List.of("support:model-rate:" + a.tenantId() + ":" + a.id()));
        if (n == null || n > 60) throw new Problem(429, "model_quota", "模型调用频率已达上限");
      } catch (Problem ex) {
        throw ex;
      } catch (Exception ex) {
        throw new Problem(503, "quota_unavailable", "共享模型配额暂不可用，已停止付费调用");
      }
    }
    if (!slots.tryAcquire()) throw new Problem(429, "model_busy", "模型任务繁忙，请稍后重试");
  }

  public void release() {
    slots.release();
  }
}
