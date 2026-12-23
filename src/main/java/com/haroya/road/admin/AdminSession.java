package com.haroya.road.admin;

import static com.haroya.road.admin.Operator.require;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.DefaultCsrfToken;

final class AdminSession {
  enum Purpose {
    REGISTER,
    CONFIRM,
    LOGIN,
    REAUTH
  }

  record Target(UUID caseNumber, Long version, String action, String reason) {
    Target {
      require(
          caseNumber != null
              && version != null
              && version >= 0
              && Set.of("RESTORE", "SEND", "SUSPEND", "LIFT", "APPOINT", "DISMISS", "OPEN")
                  .contains(action)
              && reason != null
              && reason.matches("[A-Z_]{1,40}"));
    }
  }

  record Challenge(
      Purpose purpose, long generation, Instant expires, Object options, Target target) {}

  record Review(UUID number, long version, String nickname) {}

  private final LinkedHashMap<UUID, Review> forms = new LinkedHashMap<>();

  UUID issueForm(Review review) {
    var operation = UUID.randomUUID();
    if (forms.size() >= 64) forms.pollFirstEntry();
    forms.put(operation, review);
    return operation;
  }

  boolean matches(UUID operation, Review review) {
    return review.equals(forms.get(operation));
  }

  private record Proof(Target target, Instant expires) {}

  final CsrfToken csrf =
      new DefaultCsrfToken("X-CSRF-TOKEN", "_csrf", UUID.randomUUID().toString());
  final boolean internal;
  final long generation;
  final Instant expires;
  private volatile Instant idle;
  private volatile Challenge challenge;
  private Proof proof;
  boolean pending;

  AdminSession(boolean internal, long generation, Instant now) {
    this.internal = internal;
    this.generation = generation;
    expires = now.plusSeconds(generation == 0 ? 120 : internal ? 300 : 1800);
    touch(now);
  }

  boolean valid(Instant now) {
    return now.isBefore(expires) && now.isBefore(idle);
  }

  void touch(Instant now) {
    idle = now.plusSeconds(600);
  }

  void issue(Challenge issued) {
    challenge = issued;
    proof = null;
  }

  boolean hasChallenge(Instant now) {
    return challenge != null && now.isBefore(challenge.expires());
  }

  Challenge take(Purpose purpose, Instant now) {
    var value = challenge;
    challenge = null;
    require(value != null && value.purpose() == purpose && now.isBefore(value.expires()));
    return value;
  }

  void verified(Target target, Instant now) {
    proof = new Proof(target, now.plusSeconds(60));
  }

  void consume(Target target, Instant now) {
    var value = proof;
    proof = null;
    require(
        value != null
            && value.target().equals(target)
            && now.isBefore(value.expires())
            && valid(now));
  }
}
