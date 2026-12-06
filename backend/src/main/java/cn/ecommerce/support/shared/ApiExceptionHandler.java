package cn.ecommerce.support.shared;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice
public class ApiExceptionHandler {
  private static final Logger LOG = LoggerFactory.getLogger(ApiExceptionHandler.class);

  @ExceptionHandler(Problem.class)
  ResponseEntity<?> problem(Problem ex) {
    return ResponseEntity.status(ex.status)
        .body(Map.of("code", ex.code, "detail", ex.getMessage()));
  }

  @ExceptionHandler({
    MethodArgumentNotValidException.class,
    HttpMessageNotReadableException.class,
    IllegalArgumentException.class
  })
  ResponseEntity<?> bad(Exception ex) {
    return ResponseEntity.badRequest()
        .body(Map.of("code", "invalid_request", "detail", "请求参数无效，请检查输入"));
  }

  @ExceptionHandler(DuplicateKeyException.class)
  ResponseEntity<?> duplicate() {
    return ResponseEntity.status(409)
        .body(Map.of("code", "duplicate", "detail", "请求已处理或与现有数据冲突，请刷新后重试"));
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<?> internal(Exception ex) {
    LOG.error("请求执行失败", ex);
    return ResponseEntity.internalServerError()
        .body(Map.of("code", "internal_error", "detail", "服务暂时不可用，请稍后重试"));
  }
}
