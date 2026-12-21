package com.haroya.road.sighting.api;

import java.util.UUID;

public interface SightingCounts {
  long approvedBy(UUID device);
}
