package com.haroya.road.storage.api;

import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public interface PhotoObjects {
  void put(String key, byte[] jpeg);

  void copy(String from, String to);

  Optional<byte[]> get(String key);

  InputStream open(String key);

  boolean delete(String key);

  default void deleteAfterCommit(List<String> keys) {
    if (keys.isEmpty()) return;
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            keys.forEach(PhotoObjects.this::delete);
          }
        });
  }

  URI presign(String key, Duration lifetime);

  record Stored(String key, long bytes, Instant storedAt) {}

  List<Stored> list(String prefix);

  URI presignUpload(String key, String type, long bytes, Duration lifetime);
}
