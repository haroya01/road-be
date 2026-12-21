package com.haroya.road.admin;

import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Entity
@Immutable
@Table(name = "admin_audit")
class AdminAudit {
  @Id private String operationId;
  int operatorId;
  Instant occurredAt;
  String targetRef;
  String action;
  String reason;
  String previousResult;
  String outcome;

  protected AdminAudit() {}

  AdminAudit(
      UUID operation,
      Instant now,
      String target,
      String action,
      String reason,
      String before,
      String after) {
    operationId = operation.toString();
    operatorId = 1;
    occurredAt = now;
    targetRef = target;
    this.action = action;
    this.reason = reason;
    previousResult = before;
    outcome = after;
  }
}

@Component
class AuditTrail {
  private final EntityManager em;
  private final Clock clock;

  AuditTrail(EntityManager em, Clock clock) {
    this.em = em;
    this.clock = clock;
  }

  @Transactional
  public void persist(String target, String action, String reason, String before, String after) {
    persist(UUID.randomUUID(), target, action, reason, before, after);
  }

  @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
  public void persist(
      UUID operation, String target, String action, String reason, String before, String after) {
    em.persist(new AdminAudit(operation, clock.instant(), target, action, reason, before, after));
  }
}
