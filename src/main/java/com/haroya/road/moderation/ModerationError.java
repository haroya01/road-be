package com.haroya.road.moderation;

import com.haroya.road.common.ApiException;

enum ModerationError {
  TARGET("report_target"),
  REASON("report_reason"),
  NOTE("report_note");

  private final String code;

  ModerationError(String code) {
    this.code = code;
  }

  ApiException badRequest() {
    return ApiException.badRequest(code);
  }
}
