package com.haroya.road.odpt;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.ObjectMapper;

record Operator(
    String id,
    String owner,
    String credit,
    boolean challenge,
    Set<FeedType> feeds,
    Set<String> lines) {
  enum FeedType {
    RAILWAYS,
    TRAINS,
    NOTICES,
    FARES
  }

  static List<Operator> select(ObjectMapper mapper, String ids, String challenges)
      throws IOException {
    List<Operator> catalog;
    try (var input = new ClassPathResource("odpt-operators.json").getInputStream()) {
      catalog = List.of(mapper.readValue(input, Operator[].class));
    }
    if (!ids.isBlank()) return named(catalog, ids);
    if (challenges == null) return catalog;
    var enabled = named(catalog, challenges);
    return catalog.stream().filter(op -> !op.challenge() || enabled.contains(op)).toList();
  }

  private static List<Operator> named(List<Operator> catalog, String ids) {
    return Arrays.stream(ids.split(",", -1))
        .map(String::strip)
        .filter(id -> !id.isBlank())
        .distinct()
        .map(
            id ->
                catalog.stream()
                    .filter(op -> op.id.equals(id))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown ODPT operator")))
        .toList();
  }
}
