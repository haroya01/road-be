package com.haroya.road.admin;

import static com.haroya.road.admin.AdminSession.Purpose.*;
import static com.haroya.road.admin.Operator.require;

import com.haroya.road.admin.AdminSession.Challenge;
import com.haroya.road.admin.AdminSession.Purpose;
import com.haroya.road.admin.AdminSession.Target;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnBooleanProperty("road.admin.enabled")
class AdminAuthentication {
  private final EntityManager em;
  private final Clock clock;
  private final AuditTrail audit;
  private final String host;

  AdminAuthentication(
      EntityManager em, Clock clock, AuditTrail audit, @Value("${road.admin.host}") String host) {
    this.em = em;
    this.clock = clock;
    this.audit = audit;
    this.host = host;
  }

  private Operator lock() {
    return em.find(Operator.class, 1, LockModeType.PESSIMISTIC_WRITE);
  }

  @Transactional
  long approve(ConsumedApproval approval) {
    var operator = lock();
    var before = operator.state;
    var now = clock.instant();
    require(
        now.isBefore(approval.consumedAt.plusSeconds(300))
            && em.find(ConsumedApproval.class, approval.id) == null);
    approval.consumedAt = now;
    operator.begin(approval.purpose, now);
    if (before.equals("INITIAL") || before.equals("RECOVER")) {
      em.createQuery("delete from AdminCredential k where k.generation = :generation")
          .setParameter("generation", operator.generation - 1)
          .executeUpdate();
    }
    em.persist(approval);
    audit.persist(approval.id, "APPROVE", approval.purpose, before, operator.state);
    return operator.generation;
  }

  @Transactional(readOnly = true)
  void validate(AdminSession session) {
    em.find(Operator.class, 1).check(session.generation, session.internal, clock.instant());
  }

  @Transactional
  Challenge options(AdminSession session, Purpose purpose, Target target) {
    var operator = em.find(Operator.class, 1);
    var now = clock.instant();
    if (purpose == LOGIN) require(session.generation == 0 && operator.active());
    else operator.check(session.generation, session.internal, now);
    require(session.internal == (purpose == REGISTER || purpose == CONFIRM));
    if (session.internal) require(session.pending == (purpose == CONFIRM));
    var rp =
        new Passkeys(
            host,
            operator,
            new OperatorKeys(em, operator, now, purpose == REGISTER),
            session.internal);
    Object options = rp.options(purpose);
    audit.persist(
        reference(operator), purpose + "_OPTIONS", "ISSUE", operator.state, operator.state);
    return new Challenge(purpose, operator.generation, now.plusSeconds(90), options, target);
  }

  @Transactional
  Authentication verify(AdminSession session, Challenge challenge, byte[] input) {
    var operator = lock();
    var now = clock.instant();
    operator.check(challenge.generation(), session.internal, now);
    require(session.valid(now) && now.isBefore(challenge.expires()));
    var purpose = challenge.purpose();
    var rp =
        new Passkeys(
            host,
            operator,
            new OperatorKeys(em, operator, now, purpose == REGISTER),
            session.internal);
    var before = operator.state;
    Authentication result = null;
    try {
      if (purpose == REGISTER) rp.register(challenge, input);
      else result = rp.authenticate(challenge, input);
    } catch (RuntimeException e) {
      throw new Operator.Denied();
    }
    if (purpose == CONFIRM) operator.activate();
    audit.persist(
        purpose == REAUTH ? challenge.target().caseNumber().toString() : reference(operator),
        purpose.name(),
        "PASSKEY",
        before,
        switch (purpose) {
          case REGISTER -> "PENDING";
          case CONFIRM -> "ACTIVE";
          case LOGIN -> "AUTHENTICATED";
          case REAUTH -> "VERIFIED";
        });
    return result;
  }

  @Transactional
  void logout(AdminSession session) {
    var operator = lock();
    operator.check(session.generation, false, clock.instant());
    audit.persist(reference(operator), "LOGOUT", "REQUEST", "AUTHENTICATED", "CLOSED");
  }

  @Transactional(propagation = Propagation.MANDATORY)
  void authorizeCase(AdminSession session) {
    var operator = lock();
    var now = clock.instant();
    operator.check(session.generation, false, now);
    require(!session.internal && session.valid(now));
  }

  private static String reference(Operator operator) {
    return "operator/" + operator.generation;
  }
}
