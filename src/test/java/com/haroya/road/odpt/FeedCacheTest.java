package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.support.TestClock;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class FeedCacheTest {
  @Test
  void evictsLeastRecentlyUsedAndAllowsRetry() {
    TestClock clock = new TestClock();
    clock.set(Instant.EPOCH);
    var cache = new FeedCache<String, Integer>(clock, 2);
    cache.get("a", () -> new FeedCache.Entry<>(1, Instant.MAX));
    cache.get("b", () -> new FeedCache.Entry<>(2, Instant.MAX));
    assertThat(cache.get("a", () -> new FeedCache.Entry<>(3, Instant.MAX))).isOne();
    cache.get("c", () -> new FeedCache.Entry<>(4, Instant.MAX));
    assertThatThrownBy(
            () ->
                cache.get(
                    "b",
                    () -> {
                      throw new IllegalStateException();
                    }))
        .isInstanceOf(IllegalStateException.class);
    assertThat(cache.get("b", () -> new FeedCache.Entry<>(5, Instant.MAX))).isEqualTo(5);
  }
}
