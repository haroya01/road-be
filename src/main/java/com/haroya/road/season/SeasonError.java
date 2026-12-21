package com.haroya.road.season;

import com.haroya.road.common.ApiException;
import org.springframework.http.HttpStatus;

enum SeasonError {
  UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "season_unavailable"),
  PRIVATE(HttpStatus.FORBIDDEN, "record_private"),
  MONTH(HttpStatus.BAD_REQUEST, "month"),
  CATEGORY(HttpStatus.BAD_REQUEST, "category"),
  TARGET(HttpStatus.BAD_REQUEST, "report_target"),
  CLOSED(HttpStatus.BAD_REQUEST, "month_closed"),
  VALUE(HttpStatus.BAD_REQUEST, "value"),
  COMPLETIONS(HttpStatus.BAD_REQUEST, "completed_quests");

  private final HttpStatus status;
  private final String code;

  SeasonError(HttpStatus status, String code) {
    this.status = status;
    this.code = code;
  }

  ApiException exception() {
    return new ApiException(status, code);
  }
}
