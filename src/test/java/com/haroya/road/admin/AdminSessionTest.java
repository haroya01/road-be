package com.haroya.road.admin;

import static org.assertj.core.api.Assertions.*;

import com.haroya.road.support.TestClock;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class AdminSessionTest {
  private static final Instant START = Instant.EPOCH;
  private static final UUID NUMBER = UUID.randomUUID();
  private static final AdminSession.Target TARGET =
      new AdminSession.Target(NUMBER, 4L, "RESTORE", "SAFE");

  @Test
  void restoreBindsCaseVersionReasonAndExpiresOnce() {
    var session = new AdminSession(false, 1, START);
    for (var other :
        List.of(
            new AdminSession.Target(UUID.randomUUID(), 4L, "RESTORE", "SAFE"),
            new AdminSession.Target(NUMBER, 5L, "RESTORE", "SAFE"),
            new AdminSession.Target(NUMBER, 4L, "RESTORE", "ERROR"))) {
      session.verified(TARGET, START);
      assertThatThrownBy(() -> session.consume(other, START)).isInstanceOf(Operator.Denied.class);
      assertThatThrownBy(() -> session.consume(TARGET, START)).isInstanceOf(Operator.Denied.class);
    }
    session.verified(TARGET, START);
    session.consume(TARGET, START.plusSeconds(60).minusNanos(1));
    assertThatThrownBy(() -> session.consume(TARGET, START.plusSeconds(60).minusNanos(1)))
        .isInstanceOf(Operator.Denied.class);
    session.verified(TARGET, START);
    assertThatThrownBy(() -> session.consume(TARGET, START.plusSeconds(60)))
        .isInstanceOf(Operator.Denied.class);
    assertThatThrownBy(() -> new AdminSession.Target(NUMBER, 4L, "HIDE", "SAFE"))
        .isInstanceOf(Operator.Denied.class);
  }

  @Test
  void sessionLifetimes() {
    var session = new AdminSession(false, 1, START);
    assertThat(session.valid(START.plusSeconds(599))).isTrue();
    assertThat(session.valid(START.plusSeconds(600))).isFalse();
    for (int i = 1; i <= 3; i++) session.touch(START.plusSeconds(i * 599));
    assertThat(session.valid(START.plusSeconds(1799))).isTrue();
    assertThat(session.valid(START.plusSeconds(1800))).isFalse();
    assertThat(new AdminSession(false, 0, START).valid(START.plusSeconds(120))).isFalse();
    assertThat(new AdminSession(true, 1, START).valid(START.plusSeconds(300))).isFalse();
  }

  @Test
  void challengeCannotChangePurposeOrSurviveFailure() {
    var session = new AdminSession(false, 1, START);
    var challenge =
        new AdminSession.Challenge(
            AdminSession.Purpose.REAUTH, 1, START.plusSeconds(90), new Object(), TARGET);
    session.issue(challenge);
    assertThatThrownBy(() -> session.take(AdminSession.Purpose.LOGIN, START))
        .isInstanceOf(Operator.Denied.class);
    assertThatThrownBy(() -> session.take(AdminSession.Purpose.REAUTH, START))
        .isInstanceOf(Operator.Denied.class);
    session.issue(challenge);
    assertThat(session.take(AdminSession.Purpose.REAUTH, START.plusSeconds(90).minusNanos(1)))
        .isSameAs(challenge);
  }

  @Test
  void attemptsHaveIndependentBudgets() {
    var sessions = new AdminSessions(Clock.fixed(START, ZoneOffset.UTC));
    for (int i = 0; i < 60; i++) assertThat(sessions.allow("login", "client" + i)).isTrue();
    assertThat(sessions.allow("login", "new")).isFalse();
    assertThat(sessions.allow("approve", "new")).isTrue();
  }

  @Test
  void auditIsAppendOnly() {
    assertThat(AuditTrail.class.getDeclaredMethods())
        .filteredOn(method -> !method.isSynthetic())
        .extracting(java.lang.reflect.Method::getName)
        .containsExactly("persist", "persist");
    assertThat(AdminAudit.class.isAnnotationPresent(org.hibernate.annotations.Immutable.class))
        .isTrue();
  }

  @Test
  void freshRestoreProofCannotOutliveTheSession() {
    var session = new AdminSession(false, 1, START);
    for (int i = 1; i <= 3; i++) session.touch(START.plusSeconds(i * 590));
    session.verified(TARGET, START.plusSeconds(1799));
    assertThatThrownBy(() -> session.consume(TARGET, START.plusSeconds(1800)))
        .isInstanceOf(Operator.Denied.class);
  }

  @Test
  void internalCookieCannotReuseAPublicSessionEvenAfterAnUnrelatedCookie() {
    var sessions = new AdminSessions(Clock.fixed(START, ZoneOffset.UTC));
    var request = new MockHttpServletRequest();
    var login = sessions.open(request, new MockHttpServletResponse(), false, 0);
    request.setCookies(
        new Cookie("other", "value"), new Cookie("__Host-enroll", request.getSession().getId()));
    assertThat(sessions.lookup(request, true)).isNull();
    sessions.open(request, new MockHttpServletResponse(), true, 0);
    assertThat(sessions.lookup(request, false)).isSameAs(login);
    request.setCookies(new Cookie("other", "value"));
    assertThat(sessions.lookup(request, true)).isNull();
  }

  @Test
  void publicChallengeLimitAllowsReplacementAndReleasesExpiredSlots() {
    var time = new TestClock();
    time.set(START);
    var sessions = new AdminSessions(time.withZone(ZoneOffset.UTC));
    var challenge =
        new AdminSession.Challenge(
            AdminSession.Purpose.LOGIN, 1, START.plusSeconds(90), new Object(), null);
    var loggedIn =
        sessions.open(new MockHttpServletRequest(), new MockHttpServletResponse(), false, 1);
    var reauth =
        new AdminSession.Challenge(
            AdminSession.Purpose.REAUTH, 1, START.plusSeconds(90), new Object(), TARGET);
    sessions.issue(loggedIn, reauth);
    var enrollment =
        sessions.open(new MockHttpServletRequest(), new MockHttpServletResponse(), true, 1);
    sessions.issue(
        enrollment,
        new AdminSession.Challenge(
            AdminSession.Purpose.REGISTER, 1, START.plusSeconds(90), new Object(), null));
    for (int i = 0; i < 59; i++) {
      var session =
          sessions.open(new MockHttpServletRequest(), new MockHttpServletResponse(), false, 0);
      sessions.issue(session, challenge);
    }
    var last = sessions.open(new MockHttpServletRequest(), new MockHttpServletResponse(), false, 0);
    assertThatThrownBy(() -> sessions.issue(last, challenge)).isInstanceOf(Operator.Denied.class);
    assertThat(last.hasChallenge(START)).isFalse();
    time.set(START.plusSeconds(1));
    var replacement =
        new AdminSession.Challenge(
            AdminSession.Purpose.REAUTH, 1, START.plusSeconds(91), new Object(), TARGET);
    sessions.issue(loggedIn, replacement);
    time.set(START.plusSeconds(89));
    assertThatThrownBy(() -> sessions.issue(last, challenge)).isInstanceOf(Operator.Denied.class);
    time.set(START.plusSeconds(90));
    var next =
        new AdminSession.Challenge(
            AdminSession.Purpose.LOGIN, 1, START.plusSeconds(180), new Object(), null);
    sessions.issue(last, next);
    assertThat(last.take(AdminSession.Purpose.LOGIN, time.instant())).isSameAs(next);
    assertThat(loggedIn.take(AdminSession.Purpose.REAUTH, time.instant())).isSameAs(replacement);
  }

  @Test
  void lateCompletionOfOlderApprovalCannotInvalidateNewerEnrollment() {
    var sessions = new AdminSessions(Clock.fixed(START, ZoneOffset.UTC));
    var response = new MockHttpServletResponse();
    var current = sessions.open(new MockHttpServletRequest(), response, true, 3);
    sessions.open(new MockHttpServletRequest(), new MockHttpServletResponse(), true, 2);
    var request = new MockHttpServletRequest();
    request.setCookies(response.getCookie("__Host-enroll"));
    assertThat(sessions.lookup(request, true)).isSameAs(current);
  }

  @Test
  void logoutClearsClientCookieEvenWhenServletSessionAlreadyExpired() {
    var sessions = new AdminSessions(Clock.fixed(START, ZoneOffset.UTC));
    var request = new MockHttpServletRequest();
    var response = new MockHttpServletResponse();
    sessions.close(request, response, false);
    assertThat(request.getSession(false)).isNull();
    assertThat(response.getHeader("Set-Cookie")).contains("__Host-admin=", "Max-Age=0");
  }
}
