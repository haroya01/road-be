package com.haroya.road.moderation;

import com.haroya.road.moderation.api.CaseActions.Decision;
import com.haroya.road.moderation.api.CaseQuery.HiddenBy;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "moderation_decisions")
class CaseDecision {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID caseNumber;

  @Column(nullable = false)
  private long roundNo;

  @Column(nullable = false)
  @Enumerated(EnumType.STRING)
  @JdbcTypeCode(SqlTypes.VARCHAR)
  private Decision decision;

  @Column(nullable = false)
  @Enumerated(EnumType.STRING)
  @JdbcTypeCode(SqlTypes.VARCHAR)
  private HiddenBy previousHiddenBy;

  @Column(nullable = false)
  private LocalDateTime decidedAt;

  protected CaseDecision() {}

  CaseDecision(UUID number, long round, Decision decision, HiddenBy previous, LocalDateTime now) {
    caseNumber = number;
    roundNo = round;
    this.decision = decision;
    previousHiddenBy = previous;
    decidedAt = now;
  }
}
