package com.haroya.road.moderation.api;

import com.haroya.road.device.api.Viewer;
import java.util.Set;
import java.util.UUID;

public interface BlockList {
  Set<UUID> hiddenBy(Viewer viewer);

  Set<UUID> hiddenEitherWay(Viewer viewer);

  boolean hides(Viewer viewer, UUID author);

  boolean blockedBetween(UUID first, UUID second);
}
