package com.haroya.road.find;

import static com.haroya.road.find.SyntheticAttestation.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.riders.fixture.BlindTickets;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.nio.ByteBuffer;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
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
import tools.jackson.dataformat.cbor.CBORMapper;

@IntegrationTest
@TestPropertySource(
    properties = {
      "APP_ATTEST_APP_ID=" + APP,
      "APP_ATTEST_ENVIRONMENT=development",
      "spring.datasource.hikari.maximum-pool-size=2"
    })
class FindApiTest {
  private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  @Autowired JdbcTemplate jdbc;
  @Autowired Challenges challenges;
  private static SyntheticAttestation authority;
  @TestBean X509Certificate appAttestRoot;
  @Autowired QueryContracts contracts;
  @Autowired TestClock clock;
  private final List<byte[]> issued = new ArrayList<>();
  private RestClient client;
  private KeyPair device;
  private byte[] id;
  private static KeyPair observed;

  @BeforeAll
  static void observedKey() throws Exception {
    observed = BlindTickets.pair();
  }

  static X509Certificate appAttestRoot() throws Exception {
    authority = new SyntheticAttestation();
    return authority.root;
  }

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    clock.set(NOW);
    BlindTickets.insert(jdbc, "2026Q1", LocalDate.of(2026, 1, 1), observed);
    device = pair();
    id = hash(point(device));
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (req, res) -> {})
            .build();
    var registration = authority.request(device, issue(), Fault.NONE);
    assertThat(
            client
                .post()
                .uri("/api/attest/keys")
                .body(registration)
                .retrieve()
                .toBodilessEntity()
                .getStatusCode()
                .value())
        .isEqualTo(204);
  }

  @AfterEach
  void cleanup() throws Exception {
    for (var value : issued)
      jdbc.update("delete from attest_challenges where challenge_hash = ?", hash(value));
    jdbc.update("delete from finds where key_id = ?", id);
    jdbc.update("delete from attest_keys where key_id = ?", id);
    jdbc.update("delete from observed_spent where key_id>''");
    jdbc.update("delete from observed_keys where id>''");
    jdbc.update("delete from observed_grants where granted>0");
    jdbc.update("delete from observed_times where seen>0");
  }

  @Test
  void syntheticAssertionUsesOriginalJsonBytesWithoutBearerRealPhoneStillRequired()
      throws Exception {
    var body = request(payload(issue()), 1);
    accepted(contracts.capture("find-submit-first", () -> post(body)).value());
    rejected(post(body));
    assertThat(jdbc.queryForMap("select * from finds where key_id = ?", id))
        .containsOnlyKeys("key_id", "quest")
        .containsEntry("quest", "test-find");
    state(1, 1);
  }

  @Test
  void freshProofForSameQuestConsumesChallengeAndAdvancesCounterOnce() throws Exception {
    accepted(post(request(payload(issue()), 1)));
    var challenge = issue();
    var retry =
        request(
            payload(challenge).replace("s000001", "s000002").replace("00:00:00", "00:00:01"), 3);
    accepted(contracts.capture("find-submit-retry", () -> post(retry)).value());
    assertThat(challenges.consume(challenge)).isFalse();
    state(3, 1);
    accepted(post(request(payload(issue()).replace("test-find", "TEST-find"), 4)));
    state(4, 2);
  }

  @Test
  void unregisteredKeyAndWrongEnvironment() throws Exception {
    var challenge = issue();
    var body = request(payload(challenge), 1);
    body.put("keyId", encode(new byte[32]));
    rejected(post(body));
    jdbc.update("update attest_keys set environment='production' where key_id=?", id);
    rejected(post(request(payload(challenge), 1)));
    assertThat(challenges.consume(challenge)).isTrue();
    state(0, 0);
  }

  @Test
  void badSignatureWrongAppMalformedAssertionAndEditedBytesRollBack() throws Exception {
    var challenge = issue();
    String json = payload(challenge);
    var forged = signed(json, 1, pair(), APP);
    rejected(contracts.capture("find-submit-invalid", () -> post(forged)).value());
    rejected(post(signed(json, 1, device, APP + ".other")));
    var edited = request(json, 1);
    edited.put("payload", encode(json.strip().getBytes(UTF_8)));
    rejected(post(edited));
    edited.put("payload", encode(json.replace("s000001", "s000002").getBytes(UTF_8)));
    rejected(post(edited));
    edited.put("assertion", "AA==");
    rejected(post(edited));
    state(0, 0);
    accepted(post(request(json, 1)));
  }

  @Test
  void counterMustIncreaseEvenOnFirstUseAndIsUnsigned() throws Exception {
    var json = payload(issue());
    rejected(post(request(json, 0)));
    accepted(post(request(json, 2)));
    json = payload(issue());
    rejected(post(request(json, 2)));
    rejected(post(request(json, 1)));
    state(2, 1);
    accepted(post(request(json, -1)));
    state(4294967295L, 1);
  }

  @Test
  void challengeIsSingleUseAndExpiryIsExclusive() throws Exception {
    var json = payload(issue());
    var expired = payload(issue());
    clock.set(NOW.plusSeconds(120).minusNanos(1));
    accepted(post(request(json, 1)));
    rejected(post(request(json, 2)));
    clock.set(NOW.plusSeconds(120));
    rejected(post(request(expired, 2)));
    rejected(post(request(payload(new byte[32]), 2)));
    state(1, 1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"keyId", "payload", "assertion"})
  void requiresCanonicalBoundedBase64(String field) throws Exception {
    var body = request(payload(issue()), 1);
    body.remove(field);
    rejected(post(body));
    for (String value : List.of("", "%%%", "AA", "AB==", "A".repeat(10000))) {
      body.put(field, value);
      rejected(post(body));
    }
    state(0, 0);
  }

  @Test
  void rejectsInvalidSignedFieldsUnknownStationAndAmbiguousJson() throws Exception {
    var challenge = issue();
    var json = payload(challenge);
    for (String value :
        List.of(
            "{}",
            "null",
            "{",
            json + "{}",
            json.replace("{", "{\"quest\":\"other\","),
            json.replace("test-find", ""),
            json.replace("test-find", "a".repeat(129)),
            json.replace("test-find", "a b"),
            json.replace("\"test-find\"", "123"),
            json.replace("s000001", "s999999"),
            json.replace(NOW.toString(), "2026-02-30T00:00:00Z"),
            json.replace(encode(challenge), "AA=="))) {
      rejected(post(request(value, 1)));
    }
    state(0, 0);
    accepted(post(request(json.replace("test-find", "a".repeat(128)), 1)));
  }

  @Test
  void rejectsTrailingAssertionData() throws Exception {
    var challenge = issue();
    var body = request(payload(challenge), 1);
    var assertion = Base64.getDecoder().decode(body.get("assertion"));
    body.put("assertion", encode(Arrays.copyOf(assertion, assertion.length + 1)));
    rejected(post(body));
    assertThat(challenges.consume(challenge)).isTrue();
    state(0, 0);
  }

  @Test
  void parallelFreshProofsForOneQuestKeepOneRowAndHighestCounter() throws Exception {
    var statuses = race(request(payload(issue()), 1), request(payload(issue()), 2));
    assertThat(statuses.getFirst()).isIn(200, 400);
    assertThat(statuses.getLast()).isEqualTo(200);
    state(2, 1);
  }

  @Test
  void parallelReplayCommitsOnce() throws Exception {
    var body = request(payload(issue()), 1);
    assertThat(race(body, body)).containsExactlyInAnyOrder(200, 400);
    state(1, 1);
  }

  @Test
  void parallelDifferentChallengesWithSameCounterCommitOnce() throws Exception {
    var first = issue();
    var second = issue();
    assertThat(
            race(
                request(payload(first), 1),
                request(payload(second).replace("test-find", "other"), 1)))
        .containsExactlyInAnyOrder(200, 400);
    assertThat(challenges.consume(first)).isNotEqualTo(challenges.consume(second));
    state(1, 1);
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
    var value = new byte[32];
    new SecureRandom().nextBytes(value);
    issued.add(value);
    challenges.insert(new AttestChallenge(value, clock.instant().plusSeconds(120)));
    return value;
  }

  private String payload(byte[] challenge) {
    return """
        { "station":"s000001", "quest":"test-find", "challenge":"%s", "foundAt":"%s" }
        """
        .formatted(encode(challenge), NOW);
  }

  private static List<String> values(int count) {
    var values = new ArrayList<String>();
    for (int i = 0; i < count; i++) {
      byte[] value = BlindTickets.random(256);
      value[0] = 0;
      values.add(encode(value));
    }
    return values;
  }

  private static String digest(String key, List<String> blinded) throws Exception {
    var digest = MessageDigest.getInstance("SHA-256");
    digest.update(key.getBytes(UTF_8));
    digest.update((byte) 0);
    for (String value : blinded) digest.update(Base64.getDecoder().decode(value));
    return encode(digest.digest());
  }

  private Map<String, Object> asking(String key, List<String> blinded, int counter)
      throws Exception {
    return asking(
        key,
        blinded,
        "{\"digest\":\"" + digest(key, blinded) + "\",\"challenge\":\"" + encode(issue()) + "\"}",
        counter);
  }

  private Map<String, Object> asking(String key, List<String> blinded, String json, int counter)
      throws Exception {
    var body = new HashMap<String, Object>(request(json, counter));
    body.put("key", key);
    body.put("blinded", blinded);
    return body;
  }

  private ResponseEntity<JsonNode> tickets(Map<String, Object> body) {
    return client
        .post()
        .uri("/api/observed/tickets")
        .body(body)
        .retrieve()
        .toEntity(JsonNode.class);
  }

  private ResponseEntity<JsonNode> tickets(int count, int counter) throws Exception {
    return tickets(asking("2026Q1", values(count), counter));
  }

  private static void refused(ResponseEntity<JsonNode> response, int status, String error) {
    assertThat(response.getStatusCode().value()).isEqualTo(status);
    assertThat(response.getBody().toString()).isEqualTo("{\"error\":\"" + error + "\"}");
  }

  private int grants() {
    return jdbc.queryForObject("select count(*) from observed_grants", Integer.class);
  }

  private ResponseEntity<JsonNode> pass(String purpose, byte[] challenge, int counter)
      throws Exception {
    var body =
        request(
            "{\"purpose\":\"" + purpose + "\",\"challenge\":\"" + encode(challenge) + "\"}",
            counter);
    return client.post().uri("/api/odpt/pass").body(body).retrieve().toEntity(JsonNode.class);
  }

  @Test
  void provenAppReceivesAPassAndAnotherPurposeSpendsNothing() throws Exception {
    var first = issue();
    var given = contracts.capture("feed-pass", () -> pass("feed", first, 1)).value();
    assertThat(given.getStatusCode().value()).isEqualTo(200);
    assertThat(given.getHeaders().getCacheControl()).isEqualTo("no-store");
    assertThat(given.getBody().propertyNames()).containsExactlyInAnyOrder("pass", "expiresAt");
    assertThat(given.getBody().get("expiresAt").asString()).isEqualTo("2026-01-02T00:00:00Z");
    var challenge = issue();
    var other = pass("tickets", challenge, 2);
    assertThat(other.getStatusCode().value()).isEqualTo(400);
    assertThat(other.getBody().toString()).isEqualTo("{\"error\":\"feed_pass\"}");
    assertThat(pass("feed", challenge, 2).getStatusCode().value()).isEqualTo(200);
    assertThat(pass("feed", challenge, 3).getStatusCode().is4xxClientError()).isTrue();
  }

  @Test
  void aBlindedTicketIsSignedUnblindedAndSpentWithoutLeavingWhatWasSigned() throws Exception {
    var open = (RSAPublicKey) observed.getPublic();
    var tickets =
        List.of(BlindTickets.blind(open), BlindTickets.blind(open), BlindTickets.blind(open));
    var body = asking("2026Q1", tickets.stream().map(t -> encode(t.value())).toList(), 1);
    var response = contracts.capture("observed-tickets", () -> tickets(body)).value();
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
    assertThat(response.getBody().propertyNames()).containsExactlyInAnyOrder("key", "signatures");
    assertThat(response.getBody().get("key").asString()).isEqualTo("2026Q1");
    assertThat(response.getBody().get("signatures")).hasSize(3);
    assertThat(jdbc.queryForObject("select count(*) from observed_spent", Integer.class)).isZero();
    assertThat(jdbc.queryForMap("select * from observed_grants"))
        .containsOnlyKeys("key_hash", "granted_on", "granted")
        .containsEntry("granted", 3)
        .satisfies(row -> assertThat((byte[]) row.get("key_hash")).isNotEqualTo(id));
    for (int i = 0; i < 3; i++) {
      var ticket = tickets.get(i);
      byte[] signed =
          Base64.getDecoder().decode(response.getBody().get("signatures").get(i).asString());
      assertThat(signed).hasSize(256);
      String header =
          BlindTickets.header(
              ticket.message(), BlindTickets.unblind(open, signed, ticket.inverse()), "2026Q1");
      assertThat(spend(header)).isEqualTo(204);
      assertThat(spend(header)).isEqualTo(403);
    }
  }

  private int spend(String ticket) {
    return client
        .post()
        .uri("/api/observed/times")
        .header("X-Observed-Ticket", ticket)
        .body(
            Map.of(
                "line",
                "8bc738b932",
                "station",
                "s003565",
                "toward",
                "s003667",
                "departed",
                "2025-12-31T08:01+09:00",
                "day",
                "weekday"))
        .retrieve()
        .toBodilessEntity()
        .getStatusCode()
        .value();
  }

  @Test
  void ticketsAreLimitedPerDayAndNeedAFreshProof() throws Exception {
    for (int i = 1; i <= 3; i++) assertThat(tickets(60, i).getStatusCode().value()).isEqualTo(200);
    refused(tickets(21, 4), 429, "observed_limit");
    assertThat(tickets(20, 5).getStatusCode().value()).isEqualTo(200);
    refused(tickets(1, 6), 429, "observed_limit");
    clock.set(NOW.plusSeconds(86400));
    assertThat(tickets(60, 7).getStatusCode().value()).isEqualTo(200);
    refused(tickets(1, 7), 400, "invalid_assertion");
    var again = asking("2026Q1", values(1), 8);
    assertThat(tickets(again).getStatusCode().value()).isEqualTo(200);
    refused(tickets(again), 400, "invalid_assertion");
  }

  @Test
  void refusesWrongCountsLengthsValuesAndDigestsWithoutUsingTheProof() throws Exception {
    var modulus = ((RSAPublicKey) observed.getPublic()).getModulus().toByteArray();
    byte[] one = new byte[256];
    one[255] = 1;
    byte[] n = Arrays.copyOfRange(modulus, modulus.length - 256, modulus.length);
    String good = values(1).getFirst();
    for (var blinded :
        Arrays.asList(
            null,
            List.<String>of(),
            values(61),
            Arrays.asList(good, null),
            List.of(good, ""),
            List.of("%%%"),
            List.of(good + "\n"),
            List.of(encode(new byte[255])),
            List.of(encode(new byte[257])),
            List.of(encode(new byte[256])),
            List.of(good, encode(one)),
            List.of(encode(n)))) {
      var body = asking("2026Q1", values(1), 1);
      body.put("blinded", blinded);
      refused(tickets(body), 400, "observed_request");
    }
    var challenge = encode(issue());
    var blinded = values(2);
    String digest = digest("2026Q1", blinded);
    for (String json :
        List.of(
            "{\"challenge\":\"%s\"}".formatted(challenge),
            "{\"challenge\":\"%s\",\"tickets\":2}".formatted(challenge),
            "{\"challenge\":\"%s\",\"digest\":\"%s\",\"more\":1}".formatted(challenge, digest),
            "{\"challenge\":\"%s\",\"digest\":1}".formatted(challenge),
            "{\"challenge\":\"%s\",\"digest\":\"%s\"}"
                .formatted(challenge, digest("2026Q2", blinded)),
            "{\"challenge\":\"%s\",\"digest\":\"%s\"}"
                .formatted(challenge, digest("2026Q1", blinded.reversed()))))
      refused(tickets(asking("2026Q1", blinded, json, 1)), 400, "observed_request");
    var keyless = asking("2026Q1", blinded, 1);
    keyless.remove("key");
    refused(tickets(keyless), 400, "observed_request");
    var forged = asking("2026Q1", blinded, 1);
    forged.put("assertion", "AA==");
    refused(tickets(forged), 400, "invalid_assertion");
    assertThat(grants()).isZero();
    String json = "{\"challenge\":\"%s\",\"digest\":\"%s\"}".formatted(challenge, digest);
    assertThat(tickets(asking("2026Q1", blinded, json, 1)).getStatusCode().value()).isEqualTo(200);
  }

  @Test
  void onlyTheKeyOfTodayInTokyoSigns() throws Exception {
    BlindTickets.insert(jdbc, "2025Q4", LocalDate.of(2025, 10, 1), BlindTickets.pair());
    for (String key : List.of("2025Q4", "2026Q2", "2026q1", ""))
      refused(tickets(asking(key, values(1), 1)), 409, "observed_key");
    clock.set(Instant.parse("2025-12-31T14:59:59Z"));
    refused(tickets(1, 1), 409, "observed_key");
    assertThat(tickets(asking("2025Q4", values(1), 1)).getStatusCode().value()).isEqualTo(200);
    clock.set(Instant.parse("2025-12-31T15:00:00Z"));
    refused(tickets(asking("2025Q4", values(1), 2)), 409, "observed_key");
    assertThat(tickets(1, 2).getStatusCode().value()).isEqualTo(200);
    clock.set(Instant.parse("2026-03-31T15:00:00Z"));
    refused(tickets(1, 3), 409, "observed_key");
    refused(tickets(asking("2026Q2", values(1), 3)), 409, "observed_key");
  }

  private Map<String, String> request(String json, int count) throws Exception {
    return signed(json, count, device, APP);
  }

  private Map<String, String> signed(String json, int count, KeyPair signer, String app)
      throws Exception {
    byte[] auth =
        ByteBuffer.allocate(37).put(hash(app.getBytes(UTF_8))).put((byte) 1).putInt(count).array();
    byte[] bytes = json.getBytes(UTF_8);
    var signature = Signature.getInstance("SHA256withECDSA");
    signature.initSign(signer.getPrivate());
    signature.update(hash(ByteBuffer.allocate(69).put(auth).put(hash(bytes)).array()));
    var assertion =
        new CBORMapper()
            .writeValueAsBytes(Map.of("authenticatorData", auth, "signature", signature.sign()));
    return new HashMap<>(
        Map.of("keyId", encode(id), "payload", encode(bytes), "assertion", encode(assertion)));
  }

  private ResponseEntity<JsonNode> post(Map<String, String> body) {
    return client.post().uri("/api/finds").body(body).retrieve().toEntity(JsonNode.class);
  }

  private static void accepted(ResponseEntity<JsonNode> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    assertThat(response.getBody().toString()).isEqualTo("{\"accepted\":true}");
  }

  private static void rejected(ResponseEntity<JsonNode> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(400);
    assertThat(response.getBody().toString()).isEqualTo("{\"error\":\"invalid_assertion\"}");
  }

  private void state(long count, int finds) {
    assertThat(
            jdbc.queryForObject(
                "select sign_count from attest_keys where key_id=?", Long.class, id))
        .isEqualTo(count);
    assertThat(jdbc.queryForObject("select count(*) from finds where key_id=?", Integer.class, id))
        .isEqualTo(finds);
  }
}
