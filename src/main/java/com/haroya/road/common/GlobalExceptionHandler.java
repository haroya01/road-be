package com.haroya.road.common;

import com.haroya.road.common.web.RequestLog;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

@RestControllerAdvice
class GlobalExceptionHandler {
  private static Map<String, String> error(HttpServletRequest request, String code) {
    RequestLog.error(request, code);
    return Map.of("error", code);
  }

  @ExceptionHandler(ApiException.class)
  ResponseEntity<Map<String, Object>> handle(ApiException e, HttpServletRequest request) {
    RequestLog.error(request, e.getMessage());
    Map<String, Object> body = new LinkedHashMap<>(e.details());
    body.put("error", e.getMessage());
    return ResponseEntity.status(e.status()).body(body);
  }

  @ExceptionHandler(MaxUploadSizeExceededException.class)
  ResponseEntity<Map<String, String>> tooLarge(
      MaxUploadSizeExceededException e, HttpServletRequest request) {
    return ResponseEntity.status(e.getStatusCode()).body(error(request, "too_large"));
  }

  @ExceptionHandler({HttpMessageNotReadableException.class, MultipartException.class})
  ResponseEntity<Map<String, String>> unreadable(HttpServletRequest request) {
    return ResponseEntity.badRequest().body(error(request, "body_unreadable"));
  }

  @ExceptionHandler(MethodArgumentTypeMismatchException.class)
  ResponseEntity<Map<String, String>> typeMismatch(HttpServletRequest request) {
    return ResponseEntity.badRequest().body(error(request, "type_mismatch"));
  }

  @ExceptionHandler(MissingServletRequestParameterException.class)
  ResponseEntity<Map<String, String>> missingParameter(HttpServletRequest request) {
    return ResponseEntity.badRequest().body(error(request, "missing_parameter"));
  }

  @ExceptionHandler(MissingServletRequestPartException.class)
  ResponseEntity<Map<String, String>> missingPart(HttpServletRequest request) {
    return ResponseEntity.badRequest().body(error(request, "missing_part"));
  }

  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  ResponseEntity<Map<String, String>> unsupportedMediaType(
      HttpMediaTypeNotSupportedException e, HttpServletRequest request) {
    return ResponseEntity.status(e.getStatusCode())
        .headers(e.getHeaders())
        .body(error(request, "unsupported_media_type"));
  }

  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  ResponseEntity<Map<String, String>> methodNotAllowed(
      HttpRequestMethodNotSupportedException e, HttpServletRequest request) {
    return ResponseEntity.status(e.getStatusCode())
        .headers(e.getHeaders())
        .body(error(request, "method_not_allowed"));
  }
}
