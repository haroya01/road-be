package com.haroya.road.common;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;

public class ApiException extends RuntimeException {
  private final HttpStatus status;
  private final Map<String, Object> details = new LinkedHashMap<>();

  public ApiException(HttpStatus status, String code) {
    super(code);
    this.status = status;
  }

  public HttpStatus status() {
    return status;
  }

  public Map<String, Object> details() {
    return Collections.unmodifiableMap(details);
  }

  public ApiException with(String key, Object value) {
    if ("error".equals(key)) {
      throw new IllegalArgumentException("Reserved field: error");
    }
    details.put(key, value);
    return this;
  }

  public static ApiException badRequest(String code) {
    return new ApiException(HttpStatus.BAD_REQUEST, code);
  }

  public static ApiException unauthorized() {
    return new ApiException(HttpStatus.UNAUTHORIZED, "unauthorized");
  }

  public static ApiException conflict(String code) {
    return new ApiException(HttpStatus.CONFLICT, code);
  }

  public static ApiException tooMany(String code) {
    return new ApiException(HttpStatus.TOO_MANY_REQUESTS, code);
  }
}
