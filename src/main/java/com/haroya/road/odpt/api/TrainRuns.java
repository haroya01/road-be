package com.haroya.road.odpt.api;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

public interface TrainRuns {
  record Leg(String from, String to, int depart, int arrive, int leave) {}

  record Part(
      String line,
      long train,
      @Nullable String trainType,
      @Nullable String destination,
      String credit,
      @Nullable Instant fetchedAt,
      List<Leg> legs) {}

  record Run(List<Part> parts, Instant until) {}

  Optional<Run> find(String line, long train);
}
