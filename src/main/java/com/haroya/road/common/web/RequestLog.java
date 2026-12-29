package com.haroya.road.common.web;

import com.haroya.road.common.logging.LogOutput;
import com.haroya.road.common.logging.RequestValues;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

public final class RequestLog {
  private final AtomicBoolean completed = new AtomicBoolean();
  final LogOutput.RequestId id = new LogOutput.RequestId();
  private final String method;
  private final boolean multipart;
  final RequestSql sql;
  private volatile String route = "UNMATCHED";
  private volatile String code;
  private volatile RequestFault failure;

  RequestLog(HttpServletRequest request, LongSupplier nanos, boolean measured) {
    method = RequestValues.METHODS.contains(request.getMethod()) ? request.getMethod() : "OTHER";
    String contentType = request.getContentType();
    multipart = contentType != null && contentType.regionMatches(true, 0, "multipart/", 0, 10);
    sql = new RequestSql(nanos, measured);
  }

  static RequestLog get(HttpServletRequest request) {
    return (RequestLog) request.getAttribute(RequestLog.class.getName());
  }

  public String id() {
    return id.value();
  }

  private static boolean knownCode(String code) {
    return code != null && RequestValues.CODES.contains(code);
  }

  public static void error(HttpServletRequest request, String code) {
    var log = get(request);
    if (log != null) log.code = knownCode(code) ? code : "other";
  }

  void route(String pattern) {
    route = pattern;
  }

  void failed(Throwable error) {
    if (failure == null) failure = RequestFault.from(error);
  }

  Summary finish(
      int status,
      long nanos,
      long bytes,
      boolean aborted,
      RequestFault.Window window,
      Clock clock) {
    if (!completed.compareAndSet(false, true)) return null;
    boolean empty = method.equals("HEAD") || status == 204 || status == 304;
    String error = status < 400 ? null : code;
    if (error == null && status >= 400) error = status >= 500 ? "http_5xx" : "http_4xx";
    boolean expected = status == 503 && RequestValues.EXPECTED_503.contains(error);
    RequestFault fault = failure;
    if (status >= 500 && !expected && fault == null) fault = RequestFault.from(null);
    if (expected || (aborted && status < 500)) fault = null;
    var frames =
        fault != null && !fault.frames().isEmpty() && window.claim(fault, clock.instant())
            ? fault.frames()
            : List.<String>of();
    return new Summary(
        id,
        method,
        route,
        status,
        nanos < 0 ? null : TimeUnit.NANOSECONDS.toMillis(nanos),
        RequestMetrics.size(empty ? 0 : aborted ? -1 : bytes),
        aborted,
        RequestMetrics.slow(route, multipart, nanos),
        sql.snapshot(),
        error,
        fault == null ? null : fault.kind(),
        fault == null ? null : fault.site(),
        frames);
  }

  public record Summary(
      LogOutput.RequestId id,
      String method,
      String route,
      int status,
      Long durationMs,
      String size,
      boolean aborted,
      boolean slowHttp,
      RequestSql.Snapshot sql,
      String error,
      String fault,
      String site,
      List<String> frames)
      implements LogOutput.HttpRequest {
    @Override
    public String level() {
      if (fault != null) return "ERROR";
      if (aborted) return "INFO";
      if (status == 503 || slowHttp || (sql != null && sql.slow())) return "WARN";
      return "INFO";
    }
  }
}
