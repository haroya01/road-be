package com.haroya.road.odpt;

import java.time.Instant;
import java.time.InstantSource;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

final class FeedCache<K, V> {
  record Entry<V>(V value, Instant until) {}

  private final InstantSource clock;
  private final int capacity;
  private final LinkedHashMap<K, Entry<V>> entries = new LinkedHashMap<>(16, 0.75f, true);
  private final Map<K, CompletableFuture<Entry<V>>> loading = new HashMap<>();

  FeedCache(InstantSource clock, int capacity) {
    this.clock = clock;
    this.capacity = capacity;
  }

  synchronized V peek(K key) {
    var entry = entries.get(key);
    return entry != null && clock.instant().isBefore(entry.until()) ? entry.value() : null;
  }

  V get(K key, Supplier<Entry<V>> load) {
    return getEntry(key, load).value();
  }

  Entry<V> getEntry(K key, Supplier<Entry<V>> load) {
    CompletableFuture<Entry<V>> pending;
    boolean leader;
    synchronized (this) {
      var cached = entries.get(key);
      if (cached != null && clock.instant().isBefore(cached.until())) return cached;
      entries.remove(key);
      leader = !loading.containsKey(key);
      pending = loading.computeIfAbsent(key, k -> new CompletableFuture<>());
    }
    if (leader) {
      try {
        var entry = load.get();
        synchronized (this) {
          entries.put(key, entry);
          if (entries.size() > capacity) entries.pollFirstEntry();
        }
        pending.complete(entry);
      } catch (RuntimeException | Error failure) {
        pending.completeExceptionally(failure);
        throw failure;
      } finally {
        synchronized (this) {
          loading.remove(key);
        }
      }
    }
    try {
      return pending.join();
    } catch (CompletionException e) {
      throw OdptError.UNAVAILABLE.exception();
    }
  }
}
