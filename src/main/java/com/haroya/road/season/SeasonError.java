package com.haroya.road.season;

import com.haroya.road.common.ApiException;
import org.springframework.http.HttpStatus;

enum SeasonError {
  UNAVAILABLE;

  ApiException exception() {
    return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "season_unavailable");
  }
}
