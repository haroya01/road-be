package com.haroya.road.storage.api;

import java.net.URI;
import java.time.Duration;
import java.util.Optional;

public interface PhotoObjects {
  void put(String key, byte[] jpeg);

  Optional<byte[]> get(String key);

  boolean delete(String key);

  URI presign(String key, Duration lifetime);
}
