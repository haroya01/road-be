package com.haroya.road.odpt.api;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

public interface FeedReport {
  enum Kind {
    TRAINS,
    NOTICES
  }

  record Feed(String owner, Kind kind, @Nullable Instant succeededAt, @Nullable Instant failedAt) {
    public boolean failing() {
      return failedAt != null && (succeededAt == null || succeededAt.isBefore(failedAt));
    }
  }

  List<Feed> feeds();
}
