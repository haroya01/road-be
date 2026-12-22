package com.haroya.road.common.web;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.function.LongSupplier;
import org.springframework.web.filter.OncePerRequestFilter;

public final class RequestFilter extends OncePerRequestFilter {
  private final LongSupplier nanos;
  private final Clock clock;
  private final RequestFault.Window window = new RequestFault.Window();
  private final RequestHealth health;
  private volatile boolean measured;

  public RequestFilter(LongSupplier nanos, Clock clock) {
    this.nanos = nanos;
    this.clock = clock;
    health = new RequestHealth(clock);
  }

  public RequestHealth health() {
    return health;
  }

  public void measurementEnabled(boolean enabled) {
    measured = enabled;
  }

  @Override
  protected boolean shouldNotFilterAsyncDispatch() {
    return false;
  }

  @Override
  protected boolean shouldNotFilterErrorDispatch() {
    return false;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    var log = RequestLog.get(request);
    if (log == null && request.getDispatcherType() == DispatcherType.REQUEST) {
      log = new RequestLog(request, nanos, measured);
      request.setAttribute(RequestLog.class.getName(), log);
    }
    if (log == null) {
      chain.doFilter(request, response);
      return;
    }
    if (!response.isCommitted()) response.setHeader("X-Request-Id", log.id());
    try (var mdc = log.id.bind();
        var sql = log.sql.bind()) {
      chain.doFilter(request, response);
    } catch (IOException | ServletException | RuntimeException | Error error) {
      log.failed(error);
      throw error;
    }
  }

  public RequestLog.Summary complete(
      HttpServletRequest request, int status, long elapsed, long bytes, boolean aborted) {
    var log = RequestLog.get(request);
    var summary = log == null ? null : log.finish(status, elapsed, bytes, aborted, window, clock);
    if (summary != null) health.record(summary.fault() != null);
    return summary;
  }
}
