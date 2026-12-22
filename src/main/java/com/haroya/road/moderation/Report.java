package com.haroya.road.moderation;

import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.moderation.api.TextPolicy;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "reports")
class Report {
  static final int MAX_NOTE_GRAPHEMES = 500;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID reporter;

  @Column(nullable = false, length = 16)
  private String kind;

  @Column(nullable = false, length = 64)
  private String target;

  @Column(length = 32)
  private String reason;

  @Column(length = MAX_NOTE_GRAPHEMES * TextPolicy.CODE_POINT_LIMIT_MULTIPLIER)
  private String note;

  @Column(length = 12)
  private String reportedNickname;

  @Column(nullable = false)
  private LocalDateTime createdAt;

  @Column(nullable = false)
  private long roundNo;

  static String kindName(Kind kind) {
    return kind.name().toLowerCase(Locale.ROOT);
  }

  protected Report() {}

  Report(
      UUID reporter,
      String kind,
      String target,
      String reason,
      String note,
      LocalDateTime createdAt,
      long roundNo,
      String reportedNickname) {
    this.reportedNickname = reportedNickname;
    this.roundNo = roundNo;
    this.reporter = reporter;
    this.kind = kind;
    this.target = target;
    this.reason = reason;
    this.note = note;
    this.createdAt = createdAt;
  }
}
