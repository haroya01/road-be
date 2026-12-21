package com.haroya.road.community;

import com.haroya.road.common.ApiException;
import org.springframework.http.HttpStatus;

enum CommunityError {
  FORBIDDEN(HttpStatus.FORBIDDEN, "forbidden"),
  NOT_FOUND(HttpStatus.NOT_FOUND, "not_found"),
  THREAD(HttpStatus.BAD_REQUEST, "thread"),
  LOCATION(HttpStatus.BAD_REQUEST, "location"),
  BODY_LENGTH(HttpStatus.BAD_REQUEST, "body_length"),
  COOLDOWN(HttpStatus.TOO_MANY_REQUESTS, "cooldown");

  private final HttpStatus status;
  private final String code;

  CommunityError(HttpStatus status, String code) {
    this.status = status;
    this.code = code;
  }

  ApiException exception() {
    return new ApiException(status, code);
  }
}
