package com.haroya.road.find;

import static com.haroya.road.find.SyntheticAttestation.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.security.KeyPair;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

@IntegrationTest
@TestPropertySource(
    properties = {
      "APP_ATTEST_APP_ID=" + APP,
      "APP_ATTEST_ENVIRONMENT=development",
      "spring.datasource.hikari.maximum-pool-size=2"
    })
class AttestKeyApiTest {
  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static SyntheticAttestation authority;
  @TestBean X509Certificate appAttestRoot;
  @Autowired JdbcTemplate jdbc;
  @Autowired Challenges challenges;
  @Autowired QueryContracts contracts;
  @Autowired TestClock clock;
  private final List<byte[]> issued = new ArrayList<>();
  private RestClient client;
  private KeyPair device;
  private byte[] id;

  static X509Certificate appAttestRoot() throws Exception {
    authority = new SyntheticAttestation();
    return authority.root;
  }

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    clock.set(NOW);
    device = pair();
    id = hash(point(device));
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (req, res) -> {})
            .build();
  }

  @AfterEach
  void cleanup() throws Exception {
    for (var value : issued)
      jdbc.update("delete from attest_challenges where challenge_hash = ?", hash(value));
    jdbc.update("delete from attest_keys where key_id = ?", id);
  }

  @Test
  void syntheticChainRegistersWithoutBearerRealDeviceStillRequired() throws Exception {
    var reply = client.post().uri("/api/attest/challenge").retrieve().body(JsonNode.class);
    var challenge = Base64.getDecoder().decode(reply.path("challenge").asString());
    issued.add(challenge);
    var body = authority.request(device, challenge, Fault.NONE);
    var response = contracts.capture("find-key-register", () -> post(body)).value();
    assertThat(response.getStatusCode().value()).isEqualTo(204);
    assertThat(response.getBody()).isNull();
    assertThat(row())
        .containsOnlyKeys("key_id", "public_key", "sign_count", "environment", "registered_at")
        .containsEntry("environment", "development")
        .containsEntry("sign_count", 0L)
        .containsEntry("registered_at", LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
    assertThat((byte[]) row().get("public_key")).isEqualTo(device.getPublic().getEncoded());
    rejected(post(body));
  }

  @ParameterizedTest
  @EnumSource(value = Fault.class, mode = EnumSource.Mode.EXCLUDE, names = "NONE")
  void invalidProofLeavesChallengeUsable(Fault fault) throws Exception {
    var value = issue();
    rejected(post(authority.request(device, value, fault)));
    assertThat(challenges.consume(value)).isTrue();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from attest_keys where key_id = ?", Integer.class, id))
        .isZero();
  }

  @Test
  void rejectsAnotherRootAndSubstitutedChallenge() throws Exception {
    var value = issue();
    rejected(post(new SyntheticAttestation().request(device, value, Fault.NONE)));
    var body = new HashMap<>(authority.request(device, value, Fault.NONE));
    body.put("challenge", encode(issue()));
    rejected(contracts.capture("find-key-invalid", () -> post(body)).value());
    for (byte[] challenge : issued) assertThat(challenges.consume(challenge)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"keyId", "attestation", "challenge"})
  void rejectsMissingMalformedAndWrongLengthFields(String field) throws Exception {
    var value = issue();
    var body = new HashMap<>(authority.request(device, value, Fault.NONE));
    body.remove(field);
    rejected(post(body));
    for (String input :
        List.of(
            "", "%%%", "AA==", encode(new byte[31]), encode(new byte[33]), "A".repeat(100000))) {
      body.put(field, input);
      rejected(post(body));
    }
    assertThat(challenges.consume(value)).isTrue();
  }

  @Test
  void rejectsUnissuedChallengeAndNonCanonicalBase64() throws Exception {
    rejected(post(authority.request(device, new byte[32], Fault.NONE)));
    var challenge = issue();
    var body = new HashMap<>(authority.request(device, challenge, Fault.NONE));
    body.put("challenge", encode(challenge).substring(0, 43));
    rejected(post(body));
    assertThat(challenges.consume(challenge)).isTrue();
  }

  @Test
  void rejectsTrailingCbor() throws Exception {
    var challenge = issue();
    var body = new HashMap<>(authority.request(device, challenge, Fault.NONE));
    var object = Base64.getDecoder().decode(body.get("attestation"));
    body.put("attestation", encode(java.util.Arrays.copyOf(object, object.length + 1)));
    rejected(post(body));
    assertThat(challenges.consume(challenge)).isTrue();
  }

  @Test
  void expiryIsExclusive() throws Exception {
    var expired = authority.request(device, issue(), Fault.NONE);
    var valid = authority.request(device, issue(), Fault.NONE);
    clock.set(NOW.plusSeconds(120).minusNanos(1));
    assertThat(post(valid).getStatusCode().value()).isEqualTo(204);
    clock.set(NOW.plusSeconds(120));
    rejected(post(expired));
  }

  @Test
  void newProofForSameKeyPreservesCounterAndRegistrationTime() throws Exception {
    assertThat(post(authority.request(device, issue(), Fault.NONE)).getStatusCode().value())
        .isEqualTo(204);
    jdbc.update("update attest_keys set sign_count = 42 where key_id = ?", id);
    clock.set(NOW.plusSeconds(1));
    var challenge = issue();
    assertThat(post(authority.request(device, challenge, Fault.NONE)).getStatusCode().value())
        .isEqualTo(204);
    assertThat(row())
        .containsEntry("sign_count", 42L)
        .containsEntry("registered_at", LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
    assertThat(challenges.consume(challenge)).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"development", "production"})
  void conflictingPublicKeyOrEnvironmentRollsBackConsumption(String environment) throws Exception {
    var other = (environment.equals("development") ? pair() : device).getPublic().getEncoded();
    jdbc.update(
        "insert into attest_keys(key_id,public_key,sign_count,environment,registered_at) values(?,?,7,?,now())",
        id,
        other,
        environment);
    var challenge = issue();
    rejected(post(authority.request(device, challenge, Fault.NONE)));
    assertThat(challenges.consume(challenge)).isTrue();
    assertThat((byte[]) row().get("public_key")).isEqualTo(other);
    assertThat(row()).containsEntry("sign_count", 7L);
  }

  @Test
  void concurrentReplaySucceedsOnlyOnce() throws Exception {
    var body = authority.request(device, issue(), Fault.NONE);
    assertThat(race(body, body)).containsExactlyInAnyOrder(204, 400);
  }

  @Test
  void concurrentIndependentProofsForSameKeyBothCommit() throws Exception {
    assertThat(
            race(
                authority.request(device, issue(), Fault.NONE),
                authority.request(device, issue(), Fault.NONE)))
        .containsExactly(204, 204);
    assertThat((byte[]) row().get("public_key")).isEqualTo(device.getPublic().getEncoded());
    for (var challenge : issued) assertThat(challenges.consume(challenge)).isFalse();
  }

  private List<Integer> race(Map<String, String> first, Map<String, String> second)
      throws Exception {
    var gate = new CyclicBarrier(2);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var statuses =
          pool.invokeAll(
              List.<Callable<Integer>>of(() -> submit(gate, first), () -> submit(gate, second)),
              15,
              TimeUnit.SECONDS);
      return List.of(statuses.getFirst().get(), statuses.getLast().get());
    }
  }

  private int submit(CyclicBarrier gate, Map<String, String> body) throws Exception {
    gate.await(10, TimeUnit.SECONDS);
    return post(body).getStatusCode().value();
  }

  private byte[] issue() {
    var challenge = new byte[32];
    new SecureRandom().nextBytes(challenge);
    issued.add(challenge);
    challenges.insert(new AttestChallenge(challenge, NOW.plusSeconds(120)));
    return challenge;
  }

  private Map<String, Object> row() {
    return jdbc.queryForMap("select * from attest_keys where key_id = ?", id);
  }

  private ResponseEntity<JsonNode> post(Map<String, String> body) {
    return client.post().uri("/api/attest/keys").body(body).retrieve().toEntity(JsonNode.class);
  }

  private static void rejected(ResponseEntity<JsonNode> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(400);
    assertThat(response.getBody().toString()).isEqualTo("{\"error\":\"invalid_attestation\"}");
  }
}
