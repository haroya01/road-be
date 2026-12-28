package com.haroya.road.admin;

import static com.haroya.road.admin.VirtualPasskey.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class AdminSecurityTest {
  private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
  private final AdminSessions sessions = new AdminSessions(clock);
  private final AuditTrail audit = mock(AuditTrail.class);
  private final AdminSecurity security =
      new AdminSecurity(mock(AdminAuthentication.class), sessions, HOST, clock, audit);
  private final Filter gate = security.adminChain().getFilters().getFirst();

  @ParameterizedTest
  @CsvSource({
    "false, GET,  /admin/login,                false, 200",
    "true,  GET,  /enroll,                     false, 200",
    "true,  GET,  /admin/login,                false, 404",
    "false, GET,  /enroll,                     false, 404",
    "false, GET,  /admin/assets/cards.js,      false, 200",
    "true,  GET,  /enroll/auth.css,            false, 200",
    "false, GET,  /admin/assets/cards.js,      true,  404",
    "false, POST, /admin/login,                false, 404",
    "false, HEAD, /admin/cases,                false, 404",
    "false, GET,  /admin/cases/:id/author,     true,  403",
    "false, GET,  /admin/cases/:id/photo,      false, 404",
    "false, POST, /admin/cases/:id/photo,      false, 403",
    "false, GET,  /admin/cases/no-id,          false, 404",
    "false, GET,  /admin/notices,              true,  403",
    "false, POST, /admin/notices,              true,  404",
    "true,  POST, /admin/notices,              false, 404",
    "false, GET,  /admin/stats,                true,  403",
    "false, POST, /admin/timetables/:id/open,  false, 403",
    "false, POST, /admin/people/:id/suspend,   false, 403",
    "false, GET,  /admin/recordings/line-1,    true,  403",
    "false, GET,  /admin/cards,                true,  403",
    "false, POST, /admin/cards/bundle,         false, 403",
    "false, POST, /admin/logout,               false, 403",
    "true,  POST, /enroll/approve,             false, 403",
    "false, POST, /enroll/approve,             false, 404",
    "true,  POST, /enroll/register/options,    false, 403",
    "true,  POST, /admin/auth/options,         false, 404",
    "false, POST, /admin/reauth/verify,        false, 403"
  })
  void routesWithoutASession(
      boolean internal, String method, String path, boolean query, int status) throws Exception {
    var request =
        new MockHttpServletRequest(
            method, path.replace(":id", "12345678-abcd-1234-abcd-123456789abc"));
    request.setServerName(HOST);
    if (query) request.setQueryString("page=2");
    var response = new MockHttpServletResponse();
    var next = mock(FilterChain.class);
    var filter = internal ? security.internalChain().getFilters().getFirst() : gate;

    filter.doFilter(request, response, next);

    assertThat(response.getStatus()).isEqualTo(status);
    assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    assertThat(response.getContentAsByteArray()).isEmpty();
    if (status == 200) verify(next).doFilter(request, response);
    else verifyNoInteractions(next);
  }

  @ParameterizedTest
  @CsvSource({
    "/admin/cards/bundle, application/zip, SESSION",
    "/admin/cards/bundle, application/x-www-form-urlencoded, INPUT",
    "/admin/cards, application/x-www-form-urlencoded, SESSION",
    "/admin/cards, application/json, INPUT",
    "/admin/auth/options, application/json, SESSION",
    "/admin/logout, application/x-www-form-urlencoded, SESSION",
    "/enroll/approve, application/x-www-form-urlencoded, SESSION",
    "/enroll/register/options, application/json, SESSION"
  })
  void postBodyIsCheckedBeforeSessionLookup(String path, String type, String reason)
      throws Exception {
    boolean internal = path.startsWith("/enroll/");
    var request = new MockHttpServletRequest("POST", path);
    request.setServerName(HOST);
    request.addHeader("Origin", internal ? INTERNAL : PUBLIC);
    request.setContentType(type);
    request.setContent(new byte[0]);
    var response = new MockHttpServletResponse();
    var next = mock(FilterChain.class);
    var filter = internal ? security.internalChain().getFilters().getFirst() : gate;

    filter.doFilter(request, response, next);

    assertThat(response.getStatus()).isEqualTo(403);
    verify(audit).persist(path, "REJECT", reason, "ATTEMPT", "DENIED");
    verifyNoInteractions(next);
  }

  private MockHttpServletRequest loginAttempt() {
    var request = new MockHttpServletRequest("POST", "/admin/auth/verify");
    request.setServerName(HOST);
    request.addHeader("Origin", PUBLIC);
    request.setContentType("application/json");
    request.setContent(new byte[0]);
    sessions.open(request, new MockHttpServletResponse(), false, 0);
    return request;
  }

  @Test
  void missingLengthOversizedBodyAndWrongMediaTypeAreRejectedBeforeVerification() throws Exception {
    var request = loginAttempt();
    var next = mock(FilterChain.class);
    request.setContent(null);
    assertInvalidInput(request, next);
    request.setContent(new byte[65537]);
    assertInvalidInput(request, next);
    request.setContent(new byte[65536]);
    request.setContentType("text/plain");
    assertInvalidInput(request, next);
    request.setContentType("application/json");
    var allowed = new MockHttpServletResponse();
    gate.doFilter(request, allowed, next);
    verify(next).doFilter(request, allowed);
  }

  private void assertInvalidInput(MockHttpServletRequest request, FilterChain next)
      throws Exception {
    var response = new MockHttpServletResponse();
    gate.doFilter(request, response, next);
    assertThat(response.getStatus()).isEqualTo(403);
    verifyNoInteractions(next);
  }

  @Test
  void requestWaitingOnSessionLockIsDeniedIfLogoutWins() throws Exception {
    var lookup = new CountDownLatch(1);
    var original = new MockHttpServletRequest();
    var session = sessions.open(original, new MockHttpServletResponse(), false, 1);
    var request =
        new MockHttpServletRequest("GET", "/admin/login") {
          @Override
          public HttpSession getSession(boolean create) {
            var http = super.getSession(create);
            if (!create) lookup.countDown();
            return http;
          }
        };
    request.setServerName(HOST);
    request.setSession(original.getSession());
    var response = new MockHttpServletResponse();
    var next = mock(FilterChain.class);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<?> waiting;
      synchronized (session) {
        waiting =
            pool.submit(
                () -> {
                  gate.doFilter(request, response, next);
                  return null;
                });
        assertThat(lookup.await(10, TimeUnit.SECONDS)).isTrue();
        sessions.close(original, new MockHttpServletResponse(), false);
      }
      waiting.get(10, TimeUnit.SECONDS);
    }
    assertThat(response.getStatus()).isEqualTo(403);
    verifyNoInteractions(next);
    verify(audit).persist("/admin/login", "REJECT", "SESSION", "ATTEMPT", "DENIED");
  }

  @Test
  void redispatchCannotReachLoginEvenWithAnExistingSession() throws Exception {
    var request = loginAttempt();
    request.setDispatcherType(DispatcherType.ERROR);
    var response = new MockHttpServletResponse();
    var next = mock(FilterChain.class);
    gate.doFilter(request, response, next);
    assertThat(response.getStatus()).isEqualTo(404);
    verifyNoInteractions(next);
  }

  @Test
  void missingSecurityContextClosesAuthenticatedSessionAndClearsCookie() throws Exception {
    var request = new MockHttpServletRequest("GET", "/admin/login");
    request.setServerName(HOST);
    sessions.open(request, new MockHttpServletResponse(), false, 1);
    var response = new MockHttpServletResponse();
    var next = mock(FilterChain.class);
    gate.doFilter(request, response, next);
    assertThat(response.getStatus()).isEqualTo(403);
    assertThat(request.getSession(false)).isNull();
    assertThat(response.getHeader("Set-Cookie")).contains("__Host-admin=", "Max-Age=0");
    verifyNoInteractions(next);
    verify(audit).persist("/admin/login", "REJECT", "EXPIRED", "ATTEMPT", "DENIED");
  }

  @Test
  void thirdConcurrentVerificationIsLimitedUntilAPermitReturns() throws Exception {
    var entered = new CountDownLatch(2);
    var release = new CountDownLatch(1);
    FilterChain hold =
        (request, response) -> {
          entered.countDown();
          try {
            if (!release.await(10, TimeUnit.SECONDS))
              throw new AssertionError("verification timed out");
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
          }
        };
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      Callable<Integer> attempt =
          () -> {
            var response = new MockHttpServletResponse();
            gate.doFilter(loginAttempt(), response, hold);
            return response.getStatus();
          };
      var first = pool.submit(attempt);
      var second = pool.submit(attempt);
      var next = mock(FilterChain.class);
      var third = loginAttempt();
      try {
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
        var limited = new MockHttpServletResponse();
        gate.doFilter(third, limited, next);
        assertThat(limited.getStatus()).isEqualTo(429);
        assertThat(limited.getHeader("Retry-After")).isEqualTo("60");
        verifyNoInteractions(next);
      } finally {
        release.countDown();
      }
      assertThat(first.get()).isEqualTo(200);
      assertThat(second.get()).isEqualTo(200);
      var retry = new MockHttpServletResponse();
      gate.doFilter(third, retry, next);
      verify(next).doFilter(third, retry);
    }
  }
}
