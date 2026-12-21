package com.haroya.road.sighting;

import com.haroya.road.common.ApiException;
import org.springframework.http.HttpStatus;

enum SightingError {
  NOT_FOUND(HttpStatus.NOT_FOUND, "not_found"),
  SIZE(HttpStatus.BAD_REQUEST, "size"),
  TYPE(HttpStatus.BAD_REQUEST, "type_id"),
  PHOTO(HttpStatus.BAD_REQUEST, "photo"),
  TAKEN_AT(HttpStatus.BAD_REQUEST, "taken_at"),
  DUPLICATE(HttpStatus.CONFLICT, "already_submitted"),
  LIMIT(HttpStatus.TOO_MANY_REQUESTS, "daily_limit");

  private final HttpStatus status;
  private final String code;

  SightingError(HttpStatus status, String code) {
    this.status = status;
    this.code = code;
  }

  ApiException exception() {
    return new ApiException(status, code);
  }
}
