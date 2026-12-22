package com.haroya.road.moderation;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "case_evidence")
@IdClass(CaseEvidence.Key.class)
class CaseEvidence {
  record Key(UUID caseNumber, int position) {}

  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID caseNumber;

  @Id private int position;

  @Column(columnDefinition = "text")
  private String body;

  @Column(length = 128)
  private String objectKey;

  @Column(nullable = false)
  private LocalDateTime archivedAt;
}
