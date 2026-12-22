package com.haroya.road.legacy;

import com.haroya.road.common.ApiException;
import org.springframework.http.HttpStatus;

enum NoteError {
  FORBIDDEN(HttpStatus.FORBIDDEN, "forbidden"),
  REPORT_TARGET(HttpStatus.BAD_REQUEST, "report_target"),
  REPORT_REASON(HttpStatus.BAD_REQUEST, "report_reason"),
  NOT_FOUND(HttpStatus.NOT_FOUND, "not_found"),
  BODY_LENGTH(HttpStatus.BAD_REQUEST, "body_length"),
  STATION(HttpStatus.BAD_REQUEST, "station"),
  STATIONS(HttpStatus.BAD_REQUEST, "stations"),
  CATEGORY(HttpStatus.BAD_REQUEST, "category"),
  SINCE(HttpStatus.BAD_REQUEST, "since");

  private final HttpStatus status;
  private final String code;

  NoteError(HttpStatus status, String code) {
    this.status = status;
    this.code = code;
  }

  ApiException exception() {
    return new ApiException(status, code);
  }
}
