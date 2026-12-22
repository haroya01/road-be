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
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class AdminSecurityTest {
  private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
  private final AdminSessions sessions = new AdminSessions(clock);
  private final AuditTrail audit = mock(AuditTrail.class);
  private final AdminSecurity security =
      new AdminSecurity(mock(AdminAuthentication.class), sessions, HOST, clock, audit);
  private final Filter gate = security.adminChain().getFilters().getFirst();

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
