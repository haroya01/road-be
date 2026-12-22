package com.haroya.road.riders.api;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface Recordings {
  record Recording(String name, long bytes, Instant storedAt) {
    public boolean report() {
      return name.endsWith(".report");
    }
  }

  List<Recording> recent();

  Optional<URI> download(String name);
}
