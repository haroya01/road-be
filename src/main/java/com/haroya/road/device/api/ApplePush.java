package com.haroya.road.device.api;

import java.time.Instant;
import java.util.Optional;

public interface ApplePush {
  Optional<String> providerToken(Instant now);

  String topic();
}
