package cn.ecommerce.support.shared;

public class Problem extends RuntimeException {
  public final int status;
  public final String code;

  public Problem(int status, String code, String detail) {
    super(detail);
    this.status = status;
    this.code = code;
  }

  public static Problem missing() {
    return new Problem(404, "not_found", "资源不存在或无权访问");
  }

  public static Problem conflict(String detail) {
    return new Problem(409, "state_conflict", detail);
  }

  public static Problem bad(String detail) {
    return new Problem(400, "invalid_request", detail);
  }
}
