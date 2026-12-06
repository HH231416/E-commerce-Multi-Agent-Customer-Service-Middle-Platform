package cn.ecommerce.support.agent;

import cn.ecommerce.support.shared.*;
import java.util.*;
import java.util.regex.*;

/** 对资金结果使用确定性红线；引用存在性和语义忠实度分别评估。 */
public final class AnswerGuard {
  private static final Pattern MONEY_COMPLETED =
      Pattern.compile("(退款|款项|资金).{0,8}(已到账|已退回|已成功|完成|成功到账)|(已|已经).{0,4}(完成退款|退款成功|为你退款)");

  private AnswerGuard() {}

  public static String validate(String text, Map<String, Object> metadata) {
    if (MONEY_COMPLETED.matcher(text).find())
      throw new Problem(502, "unsupported_financial_claim", "回答包含未核实的资金结果，已阻止发送，请查看售后进度或联系人工");
    if (metadata.containsKey("draft")) return text + "\n\n申请草案仅待你本人核对确认，当前尚未执行退款。";
    return text;
  }
}
