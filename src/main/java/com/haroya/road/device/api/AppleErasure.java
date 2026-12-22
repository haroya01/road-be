package com.haroya.road.device.api;

import java.util.UUID;

public interface AppleErasure {
  boolean enqueue(UUID device);

  record Requested(CurrentDevice device) {}
}
