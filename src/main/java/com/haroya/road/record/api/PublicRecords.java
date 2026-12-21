package com.haroya.road.record.api;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PublicRecords {
  record Summary(Instant updatedAt) {}

  record Journey(String day) {}

  record Content(
      List<String> ridden, List<String> visited, List<Journey> journeys, Instant updatedAt) {
    public Content {
      ridden = List.copyOf(ridden);
      visited = List.copyOf(visited);
      journeys = List.copyOf(journeys);
    }
  }

  Optional<Summary> summary(UUID device);

  Optional<Content> content(UUID device);

  boolean lockForWrite(UUID device);
}
