package com.haroya.road.odpt;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

record ReachNetwork(ReachGraph graph, List<Source> sources) {
  record Source(
      String credit,
      @Nullable String license,
      @Nullable String page,
      @Nullable Instant fetchedAt,
      @JsonIgnore Set<String> lines) {}

  List<Source> sources(Set<String> lines) {
    return sources.stream()
        .filter(source -> source.lines().stream().anyMatch(lines::contains))
        .toList();
  }
}
