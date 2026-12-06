package cn.ecommerce.support.shared;

import java.util.*;
import tools.jackson.databind.json.JsonMapper;

public final class Json {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private Json() {}

  public static String write(Object value) {
    return MAPPER.writeValueAsString(value);
  }

  @SuppressWarnings("unchecked")
  public static Map<String, Object> map(Object value) {
    if (value == null || value.toString().isBlank()) return new LinkedHashMap<>();
    return MAPPER.readValue(value.toString(), Map.class);
  }

  public static <T> T read(String value, Class<T> type) {
    return MAPPER.readValue(value, type);
  }

  public static String id() {
    return UUID.randomUUID().toString();
  }

  public static long now() {
    return System.currentTimeMillis();
  }
}
