package cn.ecommerce.support.shared;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class Db {
  public final JdbcTemplate jdbc;

  public Db(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public int update(String sql, Object... args) {
    return jdbc.update(sql, args);
  }

  public List<Map<String, Object>> list(String sql, Object... args) {
    return jdbc.query(
        sql,
        (rs, n) -> {
          Map<String, Object> row = new LinkedHashMap<>();
          for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
            String name = rs.getMetaData().getColumnLabel(i).toLowerCase(Locale.ROOT);
            StringBuilder camel = new StringBuilder();
            boolean upper = false;
            for (char c : name.toCharArray()) {
              if (c == '_') upper = true;
              else {
                camel.append(upper ? Character.toUpperCase(c) : c);
                upper = false;
              }
            }
            row.put(camel.toString(), rs.getObject(i));
          }
          return row;
        },
        args);
  }

  public Optional<Map<String, Object>> optional(String sql, Object... args) {
    return list(sql, args).stream().findFirst();
  }

  public Map<String, Object> one(String sql, Object... args) {
    return optional(sql, args).orElseThrow(Problem::missing);
  }

  public long count(String sql, Object... args) {
    Long value = jdbc.queryForObject(sql, Long.class, args);
    return value == null ? 0 : value;
  }

  public void audit(String tenant, String actor, String type, String resource, Object data) {
    update(
        "insert into audit_event(id,tenant_id,actor_id,event_type,resource_id,payload,created_at)"
            + " values(?,?,?,?,?,?,?)",
        Json.id(),
        tenant,
        actor,
        type,
        resource,
        Json.write(data),
        Json.now());
  }

  public static long number(Map<String, Object> row, String key) {
    return ((Number) row.get(key)).longValue();
  }

  public static String text(Map<String, Object> row, String key) {
    return Objects.toString(row.get(key), "");
  }
}
