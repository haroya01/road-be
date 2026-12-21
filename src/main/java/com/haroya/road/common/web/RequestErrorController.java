package com.haroya.road.common.web;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
final class RequestErrorController implements ErrorController {
  @RequestMapping("/error")
  ResponseEntity<Map<String, String>> error(HttpServletRequest request) {
    int status =
        request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) instanceof Integer value
            ? value
            : 404;
    String code = status >= 500 ? "internal_error" : "http_4xx";
    RequestLog.error(request, code);
    return ResponseEntity.status(status).body(Map.of("error", code));
  }
}
