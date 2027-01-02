package com.haroya.road.config;

import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.pathPattern;

import com.haroya.road.common.ApiException;
import com.haroya.road.common.web.RequestLog;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public final class UploadLimit extends OncePerRequestFilter {
  private static final int PROCESSING = 2;
  private static final int WAITING = 4;
  private final Semaphore requests = new Semaphore(8);
  private final Semaphore admitted = new Semaphore(PROCESSING + WAITING);
  private final Semaphore processing = new Semaphore(PROCESSING, true);
  private final OrRequestMatcher uploads =
      new OrRequestMatcher(
          pathPattern(HttpMethod.POST, "/api/cards/schedules"),
          pathPattern(HttpMethod.POST, "/api/sightings"),
          pathPattern(HttpMethod.POST, "/api/flags/notebook"),
          pathPattern(HttpMethod.PUT, "/api/flags/{id}/photo"),
          pathPattern(HttpMethod.POST, "/api/flags"));

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    String type = request.getContentType();
    return !(type != null && type.regionMatches(true, 0, "multipart/", 0, 10))
        && !uploads.matches(request);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (!requests.tryAcquire()) {
      RequestLog.error(request, "upload_busy");
      response.setStatus(503);
      response.setHeader("Retry-After", "2");
      response.setContentType("application/json");
      response.getWriter().write("{\"error\":\"upload_busy\"}");
      return;
    }
    try {
      chain.doFilter(request, response);
    } finally {
      requests.release();
    }
  }

  public interface Slot extends AutoCloseable {
    @Override
    void close();
  }

  public Slot acquire(HttpServletResponse response) {
    if (admitted.tryAcquire()) {
      try {
        if (processing.tryAcquire(10, TimeUnit.SECONDS)) {
          return () -> {
            processing.release();
            admitted.release();
          };
        }
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
      admitted.release();
    }
    response.setHeader("Retry-After", "2");
    throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "upload_busy");
  }
}
