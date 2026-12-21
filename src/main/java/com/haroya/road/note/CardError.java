package com.haroya.road.note;

import com.haroya.road.common.ApiException;
import org.springframework.http.HttpStatus;

enum CardError {
  INVALID(HttpStatus.BAD_REQUEST, "invalid_card"),
  REPORT_TARGET(HttpStatus.BAD_REQUEST, "report_target"),
  REPORT_REASON(HttpStatus.BAD_REQUEST, "report_reason"),
  REQUEST_ID(HttpStatus.BAD_REQUEST, "request_id"),
  NOT_FOUND(HttpStatus.NOT_FOUND, "not_found"),
  CONFLICT(HttpStatus.CONFLICT, "request_id");

  private final HttpStatus status;
  private final String code;

  CardError(HttpStatus status, String code) {
    this.status = status;
    this.code = code;
  }

  ApiException exception() {
    return new ApiException(status, code);
  }
}
