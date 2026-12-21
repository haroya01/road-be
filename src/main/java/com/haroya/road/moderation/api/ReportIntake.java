package com.haroya.road.moderation.api;

import java.util.UUID;

public interface ReportIntake {
  enum Kind {
    PROFILE,
    CARD,
    FLAG,
    COMMUNITY,
    NOTE
  }

  boolean accept(UUID reporter, Kind kind, String target, String reason, String note);
}
