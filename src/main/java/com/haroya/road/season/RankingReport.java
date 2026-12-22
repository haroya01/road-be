package com.haroya.road.season;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "ranking_reports")
class RankingReport {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  record Key(UUID reporter, UUID subject, String seasonMonth, String category) {}

  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID reporter;

  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID subject;

  @Column(length = 7)
  private String seasonMonth;

  @Column(length = 16)
  private String category;

  @Column(precision = 7, scale = 1, nullable = false)
  private BigDecimal score;

  @Column(nullable = false)
  private Instant reportedAt;
}
