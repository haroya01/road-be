package com.haroya.road.moderation.api;

import java.util.UUID;

public interface ReportIntake {
  enum Kind {
    PROFILE,
    CARD,
    FLAG
  }

  void accept(UUID reporter, Kind kind, String target, String reason, String note);
}
