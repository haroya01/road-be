package com.haroya.road.push;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/** 앱의 RideActivityAttributes 와 글자까지 같아야 카드가 뜬다. 역과 노선은 폰이 채운다. */
record LiveCard(Duration deliverable, Duration fresh) {
  private static final Instant SWIFT_EPOCH = Instant.parse("2001-01-01T00:00:00Z");
  static final LiveCard QUESTION = new LiveCard(Duration.ofSeconds(30), Duration.ofMinutes(20));

  Map<String, Object> payload(Instant now) {
    return Map.of(
        "aps",
        Map.of(
            "timestamp", now.getEpochSecond(),
            "event", "start",
            "attributes-type", "RideActivityAttributes",
            "attributes", Map.of("started", now.getEpochSecond() - SWIFT_EPOCH.getEpochSecond()),
            "content-state",
                Map.of("phase", "asking", "from", "", "color", "8A8F98", "progress", 0),
            "stale-date", now.plus(fresh).getEpochSecond(),
            "alert", Map.of("title", "乗車中ですか", "body", "画面のカードから記録を始められます")));
  }
}
