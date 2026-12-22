package com.haroya.road.device.fixture;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

public final class DeviceFixture implements AutoCloseable {
  private final JdbcTemplate jdbc;
  private final Queue<byte[]> tokenHashes = new ConcurrentLinkedQueue<>();

  public DeviceFixture(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public static JsonNode issue(JdbcTemplate jdbc, String nickname) {
    String token = UUID.randomUUID().toString();
    String mark = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    jdbc.update(
        "insert into devices(id,token_hash,nickname,nickname_key,mark,created_at) values (uuid_to_bin(?),unhex(sha2(?,256)),?,?,?,utc_timestamp(6))",
        UUID.randomUUID().toString(),
        token,
        nickname,
        Normalizer.normalize(nickname, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT),
        mark);
    return JsonNodeFactory.instance
        .objectNode()
        .put("token", token)
        .put("nickname", nickname)
        .put("mark", mark);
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
