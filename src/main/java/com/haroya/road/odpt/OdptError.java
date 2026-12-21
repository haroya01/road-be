package com.haroya.road.odpt;

import com.haroya.road.common.ApiException;
import org.springframework.http.HttpStatus;

enum OdptError {
  UNAVAILABLE;

  ApiException exception() {
    return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "odpt_unavailable");
  }
}
