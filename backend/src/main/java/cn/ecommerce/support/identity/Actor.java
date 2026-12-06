package cn.ecommerce.support.identity;

public record Actor(
    String id, String tenantId, String shopId, String username, String displayName, String role) {
  public boolean staff() {
    return !role.equals("CUSTOMER");
  }

  public boolean admin() {
    return role.equals("ADMIN");
  }
}
