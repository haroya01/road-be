package com.haroya.road.moderation.api;

import com.haroya.road.moderation.api.ReportIntake.Kind;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CaseQuery {
  enum Queue {
    PENDING,
    HIDDEN
  }

  enum HiddenBy {
    NONE,
    AUTO,
    MANUAL
  }

  record Cursor(LocalDateTime time, UUID number) {}

  record Reason(String code, long count) {}

  record Summary(
      UUID number,
      Kind kind,
      String target,
      long total,
      long pending,
      LocalDateTime firstAt,
      LocalDateTime lastAt,
      long round,
      long version,
      HiddenBy hiddenBy,
      LocalDateTime hiddenAt,
      List<Reason> reasons) {}

  record Page(List<Summary> items, Cursor next) {}

  record Entry(long id, String reason, String note, LocalDateTime createdAt) {
    @Override
    public String toString() {
      return "Entry[id=" + id + "]";
    }
  }

  record Outcome(
      CaseActions.Decision decision, HiddenBy previousHiddenBy, LocalDateTime decidedAt) {}

  record History(List<Entry> reports, Outcome decision, Long next) {}

  Page page(Queue queue, Kind kind, Cursor after);

  Optional<Summary> detail(UUID number);

  History history(UUID number, long round, long afterId);
}
