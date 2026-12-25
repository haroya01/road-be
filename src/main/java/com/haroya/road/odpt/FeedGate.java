package com.haroya.road.odpt;

import com.haroya.road.common.ApiException;
import com.haroya.road.odpt.api.FeedAccess;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
class FeedGate implements HandlerInterceptor, FeedAccess {
  static final String PASS = "X-Feed-Pass";
  static final String[] PATHS = {
    "/api/odpt/trains",
    "/api/odpt/notices",
    "/api/odpt/fares",
    "/api/stations/*/info",
    "/api/lines/status",
    "/api/lines/*/delays"
  };
  static final String[] REQUIRED = {
    "/api/stations/*/timetable/*",
    "/api/lines/*/running",
    "/api/lines/*/running/*",
    "/api/lines/*/runs",
    "/api/lines/*/boarding",
    "/api/lines/rider-delays",
    "/api/reach",
    "/api/reports"
  };
  private final FeedPasses passes;
  private final boolean required;
  private final LongAdder passed = new LongAdder();
  private final LongAdder missing = new LongAdder();
  private final LongAdder refused = new LongAdder();

  FeedGate(FeedPasses passes, @Value("${road.feed.pass-required:false}") boolean required) {
    this.passes = passes;
    this.required = required;
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    return check(request, required);
  }

  HandlerInterceptor always() {
    return new HandlerInterceptor() {
      @Override
      public boolean preHandle(
          HttpServletRequest request, HttpServletResponse response, Object handler) {
        return check(request, true);
      }
    };
  }

  private boolean check(HttpServletRequest request, boolean needed) {
    if (request.getDispatcherType() != DispatcherType.REQUEST) return true;
    String pass = request.getHeader(PASS);
    if (passes.valid(pass)) {
      passed.increment();
      return true;
    }
    (pass == null ? missing : refused).increment();
    if (needed) throw new ApiException(HttpStatus.UNAUTHORIZED, "feed_pass");
    return true;
  }

  @Override
  public Count count() {
    return new Count(required, passed.sum(), missing.sum(), refused.sum());
  }
}
