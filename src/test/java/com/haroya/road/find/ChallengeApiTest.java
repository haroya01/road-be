package com.haroya.road.find;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class ChallengeApiTest {
  private static final AtomicLong SEQUENCE = new AtomicLong();
  private final Instant start =
      Instant.parse("2026-12-22T01:02:03.987654321Z").plusSeconds(SEQUENCE.incrementAndGet() * 300);
  private final List<byte[]> hashes = Collections.synchronizedList(new ArrayList<>());
  @Autowired TestClock clock;
  @Autowired JdbcTemplate jdbc;
  @Autowired QueryContracts contracts;
  @Autowired Challenges challenges;
  private RestClient client;

  @BeforeEach
  void setup(@LocalServerPort int port) {
    clock.set(start);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
  }

  @AfterEach
  void cleanup() {
    for (var hash : hashes)
      jdbc.update("delete from attest_challenges where challenge_hash = ?", hash);
  }

  @Test
  void anonymousPostInsertsOnlyTheDigestAndTheReturnedExpiry() throws Exception {
    var response = contracts.capture("find-challenge-issue", this::post).value();
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
    var body = response.getBody();
    assertThat(body.propertyNames()).containsExactlyInAnyOrder("challenge", "expires");
    byte[] challenge = decode(body);
    assertThat(challenge).hasSize(32);
    assertThat(body.path("challenge").asString())
        .isEqualTo(Base64.getEncoder().encodeToString(challenge));
    var expires = Instant.parse(body.path("expires").asString());
    assertThat(expires).isEqualTo(Instant.ofEpochSecond(start.getEpochSecond() + 120));
    var row =
        jdbc.queryForMap(
            "select * from attest_challenges where challenge_hash = ?", hashes.getFirst());
    assertThat(row)
        .containsOnlyKeys("challenge_hash", "expires_at")
        .containsEntry("expires_at", LocalDateTime.ofInstant(expires, ZoneOffset.UTC));
    assertThat((byte[]) row.get("challenge_hash")).isNotEqualTo(challenge);
    assertThat(decode(post().getBody())).isNotEqualTo(challenge);
  }

  @Test
  void rejectsBeforeSqlUntilTheOldestIssueLeavesTheWindow() throws Exception {
    for (int i = 0; i < 50; i++) assertThat(post().getStatusCode().value()).isEqualTo(200);
    clock.set(start.plusMillis(999));
    var response = contracts.capture("find-challenge-limited", this::post).value();
    assertThat(response.getStatusCode().value()).isEqualTo(429);
    assertThat(response.getBody().path("error").asString()).isEqualTo("challenge_limit");
    clock.set(start.plusSeconds(1));
    assertThat(post().getStatusCode().value()).isEqualTo(200);
  }

  @Test
  void concurrentPostsShareOneLimit() throws Exception {
    var gate = new CyclicBarrier(56);
    var statuses = new ArrayList<Future<Integer>>();
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 56; i++) {
        statuses.add(
            pool.submit(
                () -> {
                  gate.await(10, TimeUnit.SECONDS);
                  return post().getStatusCode().value();
                }));
      }
      var results = new ArrayList<Integer>();
      for (var status : statuses) results.add(status.get(15, TimeUnit.SECONDS));
      assertThat(results).containsOnly(200, 429);
      assertThat(Collections.frequency(results, 200)).isEqualTo(50);
    }
  }

  @Test
  void onlyTheOriginalBytesWorkAndOnlyBeforeExpiry() throws Exception {
    var reply = post().getBody();
    byte[] challenge = decode(reply);
    byte[] other = challenge.clone();
    other[0] ^= 1;
    assertThat(challenges.consume(other)).isFalse();
    var expires = Instant.parse(reply.path("expires").asString());
    byte[] second = decode(post().getBody());
    clock.set(expires.minusNanos(1));
    assertThat(challenges.consume(challenge)).isTrue();
    assertThat(challenges.consume(challenge)).isFalse();
    clock.set(expires);
    assertThat(challenges.consume(second)).isFalse();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from attest_challenges where challenge_hash = ?",
                Integer.class,
                hashes.getLast()))
        .isOne();
  }

  @Test
  void rollbackRestoresTheChallenge(@Autowired TransactionTemplate transaction) throws Exception {
    byte[] challenge = decode(post().getBody());
    transaction.executeWithoutResult(
        status -> {
          assertThat(challenges.consume(challenge)).isTrue();
          status.setRollbackOnly();
        });
    assertThat(challenges.consume(challenge)).isTrue();
  }

  @Test
  void concurrentConsumersCanOnlyDeleteOnce() throws Exception {
    byte[] challenge = decode(post().getBody());
    var gate = new CyclicBarrier(2);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      Callable<Boolean> attempt =
          () -> {
            gate.await(10, TimeUnit.SECONDS);
            return challenges.consume(challenge);
          };
      var first = pool.submit(attempt);
      var second = pool.submit(attempt);
      assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(true, false);
    }
  }

  private ResponseEntity<JsonNode> post() throws NoSuchAlgorithmException {
    var response = client.post().uri("/api/attest/challenge").retrieve().toEntity(JsonNode.class);
    if (response.getStatusCode().is2xxSuccessful())
      hashes.add(MessageDigest.getInstance("SHA-256").digest(decode(response.getBody())));
    return response;
  }

  private static byte[] decode(JsonNode body) {
    return Base64.getDecoder().decode(body.path("challenge").asString());
  }
}
