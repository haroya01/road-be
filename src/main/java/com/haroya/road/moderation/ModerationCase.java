package com.haroya.road.moderation;

import com.haroya.road.common.ApiException;
import com.haroya.road.moderation.api.CaseActions.Decision;
import com.haroya.road.moderation.api.CaseQuery.HiddenBy;
import com.haroya.road.moderation.api.CaseQuery.Reason;
import com.haroya.road.moderation.api.CaseQuery.Summary;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "moderation_cases")
class ModerationCase {
  @Id
  @Column(name = "case_number", length = 16)
  @JdbcTypeCode(SqlTypes.BINARY)
  private UUID number;

  private String kind;
  private String target;
  private long totalCount;
  private long pendingCount;
  private LocalDateTime firstAt;
  private LocalDateTime lastAt;
  private long roundNo = 1;
  @Version private long version = 1;

  @Enumerated(EnumType.STRING)
  @JdbcTypeCode(SqlTypes.VARCHAR)
  private HiddenBy hiddenBy = HiddenBy.NONE;

  private LocalDateTime hiddenAt;

  protected ModerationCase() {}

  ModerationCase(String kind, String target) {
    number = UUID.randomUUID();
    this.kind = kind;
    this.target = target;
  }

  UUID number() {
    return number;
  }

  long round() {
    return roundNo;
  }

  boolean accept(LocalDateTime now) {
    if (pendingCount == 0) firstAt = now;
    lastAt = now;
    totalCount++;
    pendingCount++;
    if (pendingCount != 4 || hiddenBy != HiddenBy.NONE) return false;
    hiddenBy = HiddenBy.AUTO;
    hiddenAt = now;
    return true;
  }

  CaseDecision decide(
      long expectedVersion, Decision decision, LocalDateTime now, boolean archived) {
    if (version != expectedVersion) throw ApiException.conflict("case_version");
    boolean allowed =
        switch (decision) {
          case HIDE -> pendingCount > 0;
          case DISMISS -> pendingCount > 0 && (archived || hiddenBy == HiddenBy.NONE);
          case CLOSE -> pendingCount > 0;
          case RESTORE -> hiddenBy != HiddenBy.NONE;
        };
    if (!allowed) throw ApiException.conflict("case_decision");
    var outcome = new CaseDecision(number, roundNo, decision, hiddenBy, now);
    if (decision != Decision.CLOSE) {
      hiddenBy = decision == Decision.HIDE ? HiddenBy.MANUAL : HiddenBy.NONE;
      hiddenAt = decision == Decision.HIDE ? now : null;
    }
    pendingCount = 0;
    firstAt = null;
    lastAt = null;
    roundNo++;
    return outcome;
  }

  Summary summary(List<Reason> reasons) {
    return summary(reasons, null);
  }

  Summary summary(List<Reason> reasons, LocalDateTime closedAt) {
    return new Summary(
        number,
        Kind.valueOf(kind.toUpperCase(Locale.ROOT)),
        target,
        totalCount,
        pendingCount,
        firstAt,
        lastAt,
        roundNo,
        version,
        hiddenBy,
        hiddenAt,
        closedAt,
        List.copyOf(reasons));
  }
}
