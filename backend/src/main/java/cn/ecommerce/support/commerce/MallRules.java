package cn.ecommerce.support.commerce;

import cn.ecommerce.support.identity.Actor;
import cn.ecommerce.support.shared.Problem;

public final class MallRules {
  private MallRules() {}

  public static void buyer(Actor a) {
    if (a.staff()) throw new Problem(403, "buyer_required", "请使用买家账号操作");
  }

  public static void admin(Actor a) {
    if (!a.admin()) throw new Problem(403, "forbidden", "该操作需要商城管理员权限");
  }

  public static String text(String value, int max, String name) {
    if (value == null || value.isBlank() || value.length() > max)
      throw Problem.bad(name + "不能为空或超过长度限制");
    return value.strip();
  }

  public static void quantity(int q) {
    if (q < 1 || q > 99) throw Problem.bad("每项数量须为1—99");
  }

  public static void money(long amount) {
    if (amount < 0 || amount > 100_000_000L) throw Problem.bad("金额超出范围");
  }
}
