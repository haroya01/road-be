package com.haroya.road.device.fixture;

import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.springframework.jdbc.core.JdbcTemplate;

public final class DeviceFixture implements AutoCloseable {
  private final JdbcTemplate jdbc;
  private final Queue<byte[]> tokenHashes = new ConcurrentLinkedQueue<>();

  public DeviceFixture(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public void track(byte[] tokenHash) {
    tokenHashes.add(tokenHash);
  }

  public UUID idFor(byte[] tokenHash) {
    return UUID.fromString(
        jdbc.queryForObject(
            "SELECT BIN_TO_UUID(id) FROM devices WHERE token_hash = ?", String.class, tokenHash));
  }

  @Override
  public void close() {
    for (byte[] tokenHash : tokenHashes) {
      jdbc.update("DELETE FROM devices WHERE id = UUID_TO_BIN(?)", idFor(tokenHash).toString());
    }
    tokenHashes.clear();
  }
}
