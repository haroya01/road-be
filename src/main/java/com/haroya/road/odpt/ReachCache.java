package com.haroya.road.odpt;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import java.util.function.Supplier;

final class ReachCache<K, V> {
  private final int capacity;
  private final LinkedHashMap<K, V> kept = new LinkedHashMap<>(16, 0.75f, true);
  private final Map<K, CompletableFuture<Void>> loading = new HashMap<>();

  ReachCache(int capacity) {
    this.capacity = capacity;
  }

  V get(K key, Predicate<V> usable, Supplier<V> scan) {
    while (true) {
      CompletableFuture<Void> pending;
      synchronized (this) {
        var cached = kept.get(key);
        if (cached != null && usable.test(cached)) return cached;
        pending = loading.get(key);
        if (pending == null) {
          loading.put(key, new CompletableFuture<>());
          break;
        }
      }
      pending.join();
    }
    try {
      var value = scan.get();
      if (value != null && usable.test(value)) keep(key, value);
      return value;
    } finally {
      synchronized (this) {
        loading.remove(key).complete(null);
      }
    }
  }

  private synchronized void keep(K key, V value) {
    kept.put(key, value);
    if (kept.size() > capacity) kept.pollFirstEntry();
  }
}
