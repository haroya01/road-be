package com.haroya.road.device.api;

import java.util.Set;
import java.util.UUID;

public interface Suspensions {
  Set<UUID> all();

  default boolean contains(UUID device) {
    return all().contains(device);
  }
}
