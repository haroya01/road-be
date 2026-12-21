package com.haroya.road.profile;

import com.haroya.road.common.ApiException;
import org.springframework.http.HttpStatus;

enum ProfileError {
  NOT_FOUND;

  ApiException exception() {
    return new ApiException(HttpStatus.NOT_FOUND, "not_found");
  }
}
