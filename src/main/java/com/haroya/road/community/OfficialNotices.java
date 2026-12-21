package com.haroya.road.community;

import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
class OfficialNotices {
  private static final int PER_MINUTE = 30;
  private final Set<String> lines;
  private final Map<UUID, Integer> requests = new HashMap<>();
  private Instant minute;

  OfficialNotices(ObjectMapper mapper) throws IOException {
    var catalog = new HashSet<String>();
    try (var input = new ClassPathResource("odpt-operators.json").getInputStream()) {
      for (var operator : mapper.readTree(input)) {
        for (var line : operator.path("lines")) catalog.add(line.asString());
      }
    }
    lines = Set.copyOf(catalog);
  }

  void check(UUID device, String line, Instant issuedAt, Instant now) {
    if (!lines.contains(line)
        || issuedAt.isAfter(now)
        || !issuedAt.isAfter(now.minus(CommunityDraft.WINDOW))
        || !issuedAt.equals(issuedAt.truncatedTo(ChronoUnit.MICROS))) {
      throw CommunityError.NOT_FOUND.exception();
    }
    limit(device, now.truncatedTo(ChronoUnit.MINUTES));
  }

  private synchronized void limit(UUID device, Instant current) {
    if (!current.equals(minute)) {
      minute = current;
      requests.clear();
    }
    if (requests.merge(device, 1, Integer::sum) > PER_MINUTE) {
      throw CommunityError.COOLDOWN.exception();
    }
  }
}
