package cn.ecommerce.support;

import static org.junit.jupiter.api.Assertions.*;

import cn.ecommerce.support.agent.AnswerGuard;
import cn.ecommerce.support.shared.Problem;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AnswerGuardTest {
  @Test
  void unverifiedMoneyCompletionIsBlocked() {
    assertThrows(Problem.class, () -> AnswerGuard.validate("退款已到账，请查收", Map.of()));
    assertThrows(Problem.class, () -> AnswerGuard.validate("已经为你退款", Map.of()));
  }

  @Test
  void proposalDoesNotBecomeCompletedOperation() {
    String result = AnswerGuard.validate("已准备申请", Map.of("draft", Map.of("id", "draft")));
    assertTrue(result.contains("尚未执行退款"));
    assertEquals("需要等待支付渠道结果", AnswerGuard.validate("需要等待支付渠道结果", Map.of()));
  }
}
