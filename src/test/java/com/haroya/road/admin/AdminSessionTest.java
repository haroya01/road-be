package com.haroya.road.admin;

import static org.assertj.core.api.Assertions.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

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
}
