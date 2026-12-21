package com.haroya.road.record;

import com.haroya.road.common.ApiException;
import org.springframework.http.HttpStatus;

enum RecordError {
  INVALID(HttpStatus.BAD_REQUEST, "record"),
  COOLDOWN(HttpStatus.TOO_MANY_REQUESTS, "cooldown");

  private final HttpStatus status;
  private final String code;

  RecordError(HttpStatus status, String code) {
    this.status = status;
    this.code = code;
  }

  ApiException exception() {
    return new ApiException(status, code);
  }
}
