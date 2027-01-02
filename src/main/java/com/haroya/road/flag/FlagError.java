package com.haroya.road.flag;

import com.haroya.road.common.ApiException;
import org.springframework.http.HttpStatus;

enum FlagError {
  NOT_FOUND(HttpStatus.NOT_FOUND, "not_found"),
  DAY(HttpStatus.CONFLICT, "notebook_day"),
  LIMIT(HttpStatus.TOO_MANY_REQUESTS, "daily_limit"),
  SKY(HttpStatus.BAD_REQUEST, "sky"),
  AT(HttpStatus.BAD_REQUEST, "at"),
  PAGE(HttpStatus.BAD_REQUEST, "notebook_page"),
  ALIGHT(HttpStatus.FORBIDDEN, "alight"),
  SYNC_ALIGHT(HttpStatus.BAD_REQUEST, "alight"),
  TEXT(HttpStatus.BAD_REQUEST, "text"),
  PHOTO(HttpStatus.BAD_REQUEST, "photo"),
  PHOTO_LOCKED(HttpStatus.CONFLICT, "photo_locked"),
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
