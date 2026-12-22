package com.haroya.road.moderation.api;

import com.haroya.road.moderation.api.CaseQuery.Summary;
import java.util.Optional;
import java.util.UUID;

public interface CaseActions {
  enum Decision {
    HIDE,
    DISMISS,
    CLOSE,
    RESTORE
  }

  Optional<Summary> lock(UUID number);

  Summary decide(UUID number, long expectedVersion, Decision decision);
}
