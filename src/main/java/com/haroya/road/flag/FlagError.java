package com.haroya.road.flag;

import com.haroya.road.common.ApiException;
import org.springframework.http.HttpStatus;

enum FlagError {
  NOT_FOUND(HttpStatus.NOT_FOUND, "not_found"),
  ALIGHT(HttpStatus.FORBIDDEN, "alight"),
  SYNC_ALIGHT(HttpStatus.BAD_REQUEST, "alight"),
  TEXT(HttpStatus.BAD_REQUEST, "text"),
  PHOTO(HttpStatus.BAD_REQUEST, "photo"),
  UNREADABLE(HttpStatus.BAD_REQUEST, "body_unreadable"),
  REQUEST_ID(HttpStatus.BAD_REQUEST, "request_id"),
  CONFLICT(HttpStatus.CONFLICT, "request_id");

  private final HttpStatus status;
  private final String code;

  FlagError(HttpStatus status, String code) {
    this.status = status;
    this.code = code;
  }

  ApiException exception() {
    return new ApiException(status, code);
  }
}
