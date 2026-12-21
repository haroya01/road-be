package com.haroya.road.common.web;

import com.haroya.road.common.ApiException;
import java.sql.SQLTransientConnectionException;
import java.util.Map;
import java.util.concurrent.Callable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ProbeController {
  @GetMapping("/test/context/{value}")
  Map<String, String> context() {
    return org.slf4j.MDC.getCopyOfContextMap();
  }

  @GetMapping("/test/async")
  Callable<String> async() {
    return () -> "ok";
  }

  @GetMapping("/test/fail")
  void fail() {
    throw new IllegalStateException(
        "private-note", new SQLTransientConnectionException("private-note"));
  }

  @GetMapping("/test/unavailable")
  void unavailable() {
    throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "private-note");
  }

  @GetMapping("/test/odpt")
  void odpt() {
    throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "odpt_unavailable");
  }

  @GetMapping("/test/limited")
  void limited() {
    throw ApiException.tooMany("rename_cooldown").with("seconds", 60);
  }
}
