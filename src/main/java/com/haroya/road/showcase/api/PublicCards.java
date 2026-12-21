package com.haroya.road.showcase.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PublicCards {
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Cover(List<String> stations, String featured, WinterScore winter) {
    public Cover {
      stations = List.copyOf(stations);
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record WinterScore(
      String eventId,
      int version,
      int count,
      Long participants,
      Integer topPercent,
      @JsonProperty("final") boolean finalized) {}

  Optional<Cover> forDevice(UUID device);
}
