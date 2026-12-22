package com.haroya.road.device;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.RequestOutput;
import com.haroya.road.support.TestClock;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.file.*;
import java.security.*;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
@DirtiesContext
@TestPropertySource(properties = "spring.datasource.hikari.maximum-pool-size=2")
class AppleSignInTest {
  static final JsonMapper JSON = JsonMapper.builder().build();
  static final String ISSUER = "https://appleid.apple.com";
  static final String BUNDLE = "app.example";
  static final String LOGIN = "/api/auth/apple";
  static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
  static final String REFRESH = random();
  static final KeyPair CLIENT = pair("EC", 256);
  static final Map<String, String> codes = new ConcurrentHashMap<>();
  static final AtomicInteger loads = new AtomicInteger();
  static final AtomicInteger exchanges = new AtomicInteger();
  static volatile KeyPair signer = pair("RSA", 2048);
  static volatile String kid = random();
  static volatile boolean down;
  static volatile boolean keysDown;
  static volatile boolean unknownError;
  static volatile String revoked;
  static volatile boolean slow;
  static HttpServer server;
  @Autowired JdbcTemplate jdbc;
  @Autowired TestClock clock;
  @Autowired AppleCleanup cleanup;
  @Autowired com.haroya.road.device.api.AppleStatus status;
  RestClient client;
  final String subject = random();
  String nonce = random();
  static Path keyFile;
  static Path idFile;

  static String random() {
    return UUID.randomUUID().toString();
  }

  static KeyPair pair(String algorithm, int size) {
    try {
      var gen = KeyPairGenerator.getInstance(algorithm);
      gen.initialize(size);
      return gen.generateKeyPair();
    } catch (GeneralSecurityException e) {
      throw new AssertionError(e);
    }
  }

  static String b64(byte[] data) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
  }

  static String number(BigInteger n) {
    var b = n.toByteArray();
    return b64(b[0] == 0 ? Arrays.copyOfRange(b, 1, b.length) : b);
  }

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry registry) throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/auth/", AppleSignInTest::handle);
    server.setExecutor(command -> Thread.startVirtualThread(command));
    server.start();
    registry.add("APPLE_BASE_URL", () -> "http://127.0.0.1:" + server.getAddress().getPort());
    registry.add("APPLE_BUNDLE_ID", () -> BUNDLE);
    registry.add("APPLE_TEAM_ID", () -> "A".repeat(10));
    keyFile = Files.createTempDirectory(Path.of("build"), "apple-").resolve("signing.p8");
    idFile = keyFile.resolveSibling("APPLE_KEY_ID");
    registry.add("APPLE_PRIVATE_KEY_FILE", () -> keyFile.toString());
  }

  static void install(KeyPair key) throws IOException {
    Files.writeString(
        keyFile,
        "-----BEGIN PRIVATE KEY-----\n"
            + Base64.getMimeEncoder().encodeToString(key.getPrivate().getEncoded())
            + "\n-----END PRIVATE KEY-----");
    Files.writeString(idFile, "B".repeat(10));
  }

  @AfterAll
  static void stop() throws IOException {
    Files.deleteIfExists(keyFile);
    Files.deleteIfExists(idFile);
    Files.deleteIfExists(keyFile.getParent());
    server.stop(0);
  }

  static void handle(HttpExchange request) throws IOException {
    try (request) {
      if (request.getRequestURI().getPath().endsWith("/keys")) {
        loads.incrementAndGet();
        if (keysDown) {
          request.sendResponseHeaders(503, -1);
          return;
        }
        var key = (RSAPublicKey) signer.getPublic();
        reply(
            request,
            200,
            Map.of(
                "keys",
                List.of(
                    Map.of(
                        "kid",
                        kid,
                        "use",
                        "sig",
                        "alg",
                        "RS256",
                        "kty",
                        "RSA",
                        "n",
                        number(key.getModulus()),
                        "e",
                        number(key.getPublicExponent())))));
        return;
      }
      var fields = new HashMap<String, String>();
      for (String part : new String(request.getRequestBody().readAllBytes(), UTF_8).split("&")) {
        String[] kv = part.split("=", 2);
        fields.put(kv[0], URLDecoder.decode(kv[1], UTF_8));
      }
      if (!BUNDLE.equals(fields.get("client_id")) || !validSecret(fields.get("client_secret"))) {
        reply(request, 400, Map.of("error", "invalid_client"));
        return;
      }
      if (request.getRequestURI().getPath().endsWith("/revoke")) {
        if ("refresh_token".equals(fields.get("token_type_hint"))) revoked = fields.get("token");
        request.sendResponseHeaders(down ? 503 : 200, -1);
        return;
      }
      exchanges.incrementAndGet();
      if (slow)
        try {
          Thread.sleep(3500);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      if (down) {
        reply(request, 503, Map.of());
        return;
      }
      if (unknownError) {
        reply(request, 400, Map.of("error", "unexpected"));
        return;
      }
      String jwt = codes.remove(fields.get("code"));
      if (jwt == null || !"authorization_code".equals(fields.get("grant_type")))
        reply(request, 400, Map.of("error", "invalid_grant"));
      else reply(request, 200, Map.of("id_token", jwt, "refresh_token", REFRESH));
    }
  }

  static boolean validSecret(String jwt) {
    try {
      var parts = jwt.split("[.]");
      var verify = Signature.getInstance("SHA256withECDSAinP1363Format");
      verify.initVerify(CLIENT.getPublic());
      verify.update((parts[0] + "." + parts[1]).getBytes(UTF_8));
      var header = JSON.readTree(Base64.getUrlDecoder().decode(parts[0]));
      var payload = JSON.readTree(Base64.getUrlDecoder().decode(parts[1]));
      return verify.verify(Base64.getUrlDecoder().decode(parts[2]))
          && header.path("alg").asString().equals("ES256")
          && header.path("kid").asString().equals("B".repeat(10))
          && payload.path("aud").asString().equals(ISSUER)
          && payload.path("sub").asString().equals(BUNDLE)
          && payload.path("iss").asString().equals("A".repeat(10))
          && payload.path("exp").asLong() > payload.path("iat").asLong();
    } catch (Exception e) {
      return false;
    }
  }

  static void reply(HttpExchange r, int status, Object body) throws IOException {
    byte[] data = JSON.writeValueAsBytes(body);
    r.sendResponseHeaders(status, data.length);
    r.getResponseBody().write(data);
  }

  @BeforeEach
  void setup(@LocalServerPort int port) throws IOException {
    install(CLIENT);
    clock.set(NOW);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (req, res) -> {})
            .build();
    revoked = null;
  }

  @AfterEach
  void clear() {
    down = false;
    slow = false;
    keysDown = false;
    unknownError = false;
    codes.clear();
    for (String name : List.of(first, second)) {
      jdbc.update("delete from devices where nickname=?", name);
    }
  }

  final String first = random().substring(0, 10);
  final String second = random().substring(0, 10);

  String jwt(Map<String, Object> claims, KeyPair pair, String keyId) throws Exception {
    String data =
        b64(JSON.writeValueAsBytes(Map.of("alg", "RS256", "kid", keyId)))
            + "."
            + b64(JSON.writeValueAsBytes(claims));
    var signature = Signature.getInstance("SHA256withRSA");
    signature.initSign(pair.getPrivate());
    signature.update(data.getBytes(UTF_8));
    return data + "." + b64(signature.sign());
  }

  Map<String, Object> claims() throws Exception {
    long now = clock.instant().getEpochSecond();
    return new HashMap<>(
        Map.of(
            "iss",
            ISSUER,
            "aud",
            BUNDLE,
            "sub",
            subject,
            "iat",
            now,
            "exp",
            now + 60,
            "nonce",
            HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(nonce.getBytes(UTF_8)))));
  }

  Map<String, String> request() throws Exception {
    nonce = random();
    var token = jwt(claims(), signer, kid);
    var code = random() + "+/";
    codes.put(code, token);
    return new HashMap<>(Map.of("authorizationCode", code, "identityToken", token, "nonce", nonce));
  }

  ResponseEntity<JsonNode> post(String path, Object body) {
    return client.post().uri(path).body(body).retrieve().toEntity(JsonNode.class);
  }

  String ticket() throws Exception {
    var response = post(LOGIN, request());
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    assertThat(response.getBody().path("nicknameRequired").asBoolean()).isTrue();
    return response.getBody().get("signupToken").asString();
  }

  ResponseEntity<JsonNode> signup(String ticket, String nickname) {
    return post(LOGIN + "/signup", Map.of("signupToken", ticket, "nickname", nickname));
  }

  int me(JsonNode issued, HttpMethod method) {
    return client
        .method(method)
        .uri("/api/me")
        .headers(h -> h.setBearerAuth(issued.get("token").asString()))
        .exchange((req, res) -> res.getStatusCode().value());
  }

  @ParameterizedTest
  @ValueSource(strings = {"name", "email"})
  void refusesPersonalFieldsBeforeExchange(String field) throws Exception {
    var body = request();
    body.put(field, random());
    int before = exchanges.get();
    assertThat(post(LOGIN, body).getStatusCode().value()).isEqualTo(400);
    assertThat(exchanges.get()).isEqualTo(before);
    assertThat(
            post(
                    LOGIN + "/signup",
                    Map.of(field, random(), "nickname", first, "signupToken", random()))
                .getStatusCode()
                .value())
        .isEqualTo(400);
  }

  @Test
  void oldRouteRemoved() {
    assertThat(post("/api/devices", Map.of("nickname", first)).getStatusCode().value())
        .isEqualTo(404);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "signature",
        "iss",
        "aud",
        "exp",
        "nonce",
        "missingNonce",
        "kid",
        "exchange",
        "bad"
      })
  void rejectsInvalidCredentials(String fault) throws Exception {
    var body = request();
    var claims = claims();
    switch (fault) {
      case "exp" -> claims.put(fault, NOW.getEpochSecond());
      case "iss", "aud", "nonce" -> claims.put(fault, random());
      case "missingNonce" -> claims.remove("nonce");
      case "exchange" -> {
        var other = claims();
        other.put("sub", random());
        codes.put(body.get("authorizationCode"), jwt(other, signer, kid));
      }
    }
    body.put(
        "identityToken",
        fault.equals("bad")
            ? "bad"
            : jwt(
                claims,
                fault.equals("signature") ? pair("RSA", 2048) : signer,
                fault.equals("kid") ? random() : kid));
    int before = exchanges.get();
    var response = post(LOGIN, body);
    assertThat(response.getStatusCode().value()).isEqualTo(401);
    assertThat(response.getBody()).isEqualTo(JSON.valueToTree(Map.of("error", "unauthorized")));
    assertThat(exchanges.get() - before).isEqualTo(fault.equals("exchange") ? 1 : 0);
  }

  @Test
  void exchangeMayOmitNonce() throws Exception {
    var body = request();
    var exchanged = claims();
    exchanged.remove("nonce");
    exchanged.remove("iat");
    codes.put(body.get("authorizationCode"), jwt(exchanged, signer, kid));
    var response = post(LOGIN, body);
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    signup(response.getBody().get("signupToken").asString(), first);
    assertThat(hasRefresh()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"nonce", "nullNonce", "iss", "aud", "exp", "signature"})
  void rejectsInvalidExchangeIdentity(String fault) throws Exception {
    var body = request();
    var exchanged = claims();
    switch (fault) {
      case "nonce", "iss", "aud" -> exchanged.put(fault, random());
      case "nullNonce" -> exchanged.put("nonce", null);
      case "exp" -> exchanged.put(fault, NOW.getEpochSecond());
    }
    codes.put(
        body.get("authorizationCode"),
        jwt(exchanged, fault.equals("signature") ? pair("RSA", 2048) : signer, kid));
    assertThat(post(LOGIN, body).getStatusCode().value()).isEqualTo(401);
  }

  @Test
  void forgedRequestsCannotSpendLoginOrSignupAllowance() throws Exception {
    clock.set(NOW.plusSeconds(120));
    var forged = request();
    forged.put("identityToken", jwt(claims(), pair("RSA", 2048), kid));
    int before = exchanges.get();
    for (int i = 0; i < 61; i++)
      assertThat(post(LOGIN, forged).getStatusCode().value()).isEqualTo(401);
    assertThat(exchanges.get()).isEqualTo(before);
    String pending = ticket();
    for (int i = 0; i < 121; i++)
      assertThat(signup(random(), first).getStatusCode().value()).isEqualTo(401);
    assertThat(signup(pending, first).getStatusCode().value()).isEqualTo(201);
    assertThat(post(LOGIN, request()).getStatusCode().value()).isEqualTo(200);
  }

  @Test
  void changingUnknownKidsCannotExhaustRotationForTheMinute() throws Exception {
    clock.set(NOW.plusSeconds(180));
    ticket();
    int before = loads.get();
    var body = request();
    for (int i = 0; i < 65; i++) {
      body.put("identityToken", jwt(claims(), signer, random()));
      assertThat(post(LOGIN, body).getStatusCode().value()).isIn(401, 503);
    }
    assertThat(loads.get()).isEqualTo(before + 1);
    ticket();
    kid = random();
    signer = pair("RSA", 2048);
    var rotated = request();
    clock.set(NOW.plusMillis(180999));
    assertThat(post(LOGIN, rotated).getStatusCode().value()).isEqualTo(503);
    clock.set(NOW.plusSeconds(181));
    body.put("identityToken", jwt(claims(), signer, random()));
    assertThat(post(LOGIN, body).getStatusCode().value()).isEqualTo(401);
    var response = post(LOGIN, rotated);
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    assertThat(
            signup(response.getBody().get("signupToken").asString(), first).getStatusCode().value())
        .isEqualTo(201);
    assertThat(loads.get()).isEqualTo(before + 2);
  }

  @Test
  void keysRotateAndCodeIsSingleUse() throws Exception {
    var body = request();
    assertThat(post(LOGIN, body).getStatusCode().value()).isEqualTo(200);
    int before = loads.get();
    assertThat(post(LOGIN, body).getStatusCode().value()).isEqualTo(401);
    assertThat(loads.get()).isEqualTo(before);
    clock.set(NOW.plusSeconds(240));
    kid = random();
    signer = pair("RSA", 2048);
    signup(ticket(), first);
    assertThat(loads.get()).isEqualTo(before + 1);
  }

  @Test
  void nicknameRetryAndTransfer() throws Exception {
    var registered = signup(ticket(), first);
    assertThat(registered.getStatusCode().value()).isEqualTo(201);
    var original = registered.getBody();
    var body = request();
    var other = claims();
    other.put("sub", random());
    body.put("identityToken", jwt(other, signer, kid));
    codes.put(body.get("authorizationCode"), body.get("identityToken"));
    String pending = post(LOGIN, body).getBody().get("signupToken").asString();
    int count = exchanges.get();
    clock.set(NOW.plusSeconds(599));
    assertThat(signup(pending, first).getStatusCode().value()).isEqualTo(409);
    assertThat(signup(pending, second).getStatusCode().value()).isEqualTo(201);
    assertThat(exchanges.get()).isEqualTo(count);
    var next = post(LOGIN, request()).getBody();
    assertThat(next.get("mark")).isEqualTo(original.get("mark"));
    assertThat(next.get("nickname").asString()).isEqualTo(first);
    assertThat(me(original, HttpMethod.GET)).isEqualTo(401);
    assertThat(me(next, HttpMethod.GET)).isEqualTo(200);
  }

  @Test
  void oneTicketCreatesOnlyOneDevice() throws Exception {
    String ticket = ticket();
    var barrier = new CyclicBarrier(2);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var a =
          pool.submit(
              () -> {
                barrier.await();
                return signup(ticket, first).getStatusCode().value();
              });
      var b =
          pool.submit(
              () -> {
                barrier.await();
                return signup(ticket, second).getStatusCode().value();
              });
      assertThat(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(201, 401);
    }
    assertThat(signup(ticket, first).getStatusCode().value()).isEqualTo(401);
  }

  void sweep() {
    cleanup.run();
  }

  @Test
  void expiresAtTenMinutes() throws Exception {
    String ticket = ticket();
    clock.set(NOW.plusSeconds(600));
    assertThat(signup(ticket, first).getStatusCode().value()).isEqualTo(401);
    sweep();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from apple_identities where ticket_hash=?",
                Integer.class,
                DeviceHashes.tokenHash(UUID.fromString(ticket))))
        .isZero();
  }

  @Test
  void eraseQueuesOnlyCiphertextAndAllowsRejoin() throws Exception {
    var original = signup(ticket(), first).getBody();
    down = true;
    assertThat(me(original, HttpMethod.DELETE)).isEqualTo(204);
    var ciphertext = jdbc.queryForObject("select ciphertext from apple_revocations", byte[].class);
    assertThat(new String(ciphertext, UTF_8)).doesNotContain(REFRESH);
    sweep();
    assertThat(revoked).isEqualTo(REFRESH);
    down = false;
    var next = signup(ticket(), first).getBody();
    assertThat(next.get("mark")).isNotEqualTo(original.get("mark"));
    clock.set(NOW.plusSeconds(301));
    revoked = null;
    sweep();
    assertThat(revoked).isEqualTo(REFRESH);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from apple_revocations where ciphertext=?",
                Integer.class,
                ciphertext))
        .isZero();
  }

  @Test
  void failedRevokeExpiresAtSevenDays() throws Exception {
    var original = signup(ticket(), first).getBody();
    assertThat(me(original, HttpMethod.DELETE)).isEqualTo(204);
    var data = jdbc.queryForObject("select ciphertext from apple_revocations", byte[].class);
    down = true;
    clock.set(NOW.plusSeconds(7 * 86400 - 1));
    sweep();
    assertThat(revoked).isEqualTo(REFRESH);
    revoked = null;
    clock.set(NOW.plusSeconds(7 * 86400));
    sweep();
    assertThat(revoked).isNull();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from apple_revocations where ciphertext=?", Integer.class, data))
        .isZero();
  }

  @Test
  void onlyOneOfTwoSubmissionsCanExchangeTheCode() throws Exception {
    var body = request();
    var barrier = new CyclicBarrier(2);
    Callable<ResponseEntity<JsonNode>> action =
        () -> {
          barrier.await();
          return post(LOGIN, body);
        };
    try (var pool = Executors.newFixedThreadPool(2)) {
      var a = pool.submit(action);
      var b = pool.submit(action);
      var results = List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
      assertThat(results)
          .extracting(r -> r.getStatusCode().value())
          .containsExactlyInAnyOrder(200, 401);
      for (var r : results)
        if (r.getStatusCode().value() == 200)
          assertThat(
                  signup(r.getBody().get("signupToken").asString(), first).getStatusCode().value())
              .isEqualTo(201);
    }
  }

  @Test
  void credentialsDoNotEnterTheLogOrPlaintextStorage() throws Exception {
    var input = request();
    try (var output = new RequestOutput()) {
      var response = post(LOGIN, input);
      var event = output.find(response.getHeaders().get("X-Request-Id"), 200);
      assertThat(event.get("sql_count").asInt()).isEqualTo(4);
      String ticket = response.getBody().get("signupToken").asString();
      input.values().forEach(output::excludes);
      output.excludes(subject);
      output.excludes(REFRESH);
      output.excludes(ticket);
      var row =
          jdbc.queryForMap(
              "select subject_hash,ciphertext from apple_identities where ticket_hash=?",
              DeviceHashes.tokenHash(UUID.fromString(ticket)));
      assertThat((byte[]) row.get("subject_hash"))
          .hasSize(32)
          .isNotEqualTo(DeviceHashes.digest(subject));
      assertThat(new String((byte[]) row.get("ciphertext"), UTF_8)).doesNotContain(REFRESH);
      assertThat(signup(ticket, first).getStatusCode().value()).isEqualTo(201);
    }
  }

  @Test
  void unavailablePublicKeysStillBlockLogin() throws Exception {
    clock.set(NOW.plusSeconds(7200));
    keysDown = true;
    assertThat(post(LOGIN, request()).getStatusCode().value()).isEqualTo(503);
  }

  @Test
  void exchangeOutageIsBoundedAndNextLoginRecovers() throws Exception {
    down = true;
    assertThat(signup(ticket(), first).getStatusCode().value()).isEqualTo(201);
    assertThat(hasRefresh()).isFalse();
    slow = true;
    Assertions.assertTimeout(
        java.time.Duration.ofSeconds(3),
        () -> assertThat(post(LOGIN, request()).getStatusCode().value()).isEqualTo(200));
    slow = false;
    down = false;
    unknownError = true;
    assertThat(post(LOGIN, request()).getStatusCode().value()).isEqualTo(200);
    assertThat(hasRefresh()).isFalse();
    unknownError = false;
    assertThat(post(LOGIN, request()).getStatusCode().value()).isEqualTo(200);
    assertThat(hasRefresh()).isTrue();
    down = true;
    assertThat(post(LOGIN, request()).getStatusCode().value()).isEqualTo(200);
    assertThat(hasRefresh()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"account-delete", "account-deleted"})
  void signedNotificationsAreIdempotent(String deletion) throws Exception {
    var account = signup(ticket(), first).getBody();
    var path = LOGIN + "/notifications";
    for (String type : List.of("consent-revoked", deletion)) {
      var event =
          Map.<String, Object>of(
              "aud",
              BUNDLE,
              "iss",
              ISSUER,
              "iat",
              clock.instant().getEpochSecond(),
              "jti",
              random(),
              "events",
              Map.of("sub", subject, "type", type, "event_time", clock.instant().getEpochSecond()));
      assertThat(
              post(path, Map.of("payload", jwt(event, pair("RSA", 2048), kid)))
                  .getStatusCode()
                  .value())
          .isEqualTo(401);
      assertThat(me(account, HttpMethod.GET)).isEqualTo(200);
      var notification = Map.of("payload", jwt(event, signer, kid));
      for (int i = 0; i < 2; i++)
        assertThat(post(path, notification).getStatusCode().value()).isEqualTo(200);
      assertThat(me(account, HttpMethod.GET)).isEqualTo(401);

      if (type.equals("consent-revoked")) {
        account = post(LOGIN, request()).getBody();
        post(path, notification);
        assertThat(me(account, HttpMethod.GET)).isEqualTo(200);
      } else {
        assertThat(
                jdbc.queryForObject(
                    "select count(*) from devices where nickname=?", Integer.class, first))
            .isZero();
        sweep();
        var rejoined = signup(ticket(), second).getBody();
        post(path, notification);
        assertThat(me(rejoined, HttpMethod.GET)).isEqualTo(200);
      }
    }
  }

  boolean hasRefresh() {
    return jdbc.queryForObject(
        "select a.ciphertext is not null from apple_identities a join devices d on a.device=d.id where d.nickname=?",
        Boolean.class,
        first);
  }

  String delete(JsonNode account) {
    var response =
        client
            .delete()
            .uri("/api/me")
            .headers(h -> h.setBearerAuth(account.get("token").asString()))
            .retrieve()
            .toBodilessEntity();
    assertThat(response.getStatusCode().value()).isEqualTo(204);
    return response.getHeaders().getFirst("Apple-Revoke");
  }

  @Test
  void keyArrivalRotationAndBacklog() throws Exception {
    Files.delete(keyFile);
    Files.delete(idFile);
    assertThat(status.key().name()).isEqualTo("MISSING");
    int before = exchanges.get();
    var body = request();
    String ticket = post(LOGIN, body).getBody().get("signupToken").asString();
    var firstPhone = signup(ticket, first).getBody();
    assertThat(hasRefresh()).isFalse();
    assertThat(exchanges.get()).isEqualTo(before);
    body.put("authorizationCode", random());
    assertThat(post(LOGIN, body).getStatusCode().value()).isEqualTo(401);
    assertThat(me(firstPhone, HttpMethod.GET)).isEqualTo(200);
    install(CLIENT);
    var next = post(LOGIN, request()).getBody();
    assertThat(next.get("mark")).isEqualTo(firstPhone.get("mark"));
    assertThat(hasRefresh()).isTrue();
    Files.writeString(keyFile, random());
    var broken = post(LOGIN, request()).getBody();
    assertThat(me(broken, HttpMethod.GET)).isEqualTo(200);
    assertThat(hasRefresh()).isTrue();
    install(pair("EC", 256));
    var rejected = post(LOGIN, request()).getBody();
    assertThat(me(rejected, HttpMethod.GET)).isEqualTo(200);
    assertThat(hasRefresh()).isTrue();
    assertThat(status.key().name()).isEqualTo("REJECTED");
    assertThat(delete(rejected)).isEqualTo("queued");
    assertThat(status.pending()).isOne();
    Files.delete(keyFile);
    sweep();
    assertThat(revoked).isNull();
    install(CLIENT);
    assertThat(status.key().name()).isEqualTo("PRESENT");
    sweep();
    assertThat(revoked).isEqualTo(REFRESH);
    assertThat(jdbc.queryForObject("select count(*) from apple_revocations", Integer.class))
        .isZero();
  }

  @Test
  void noRefreshStillDeletesAndPreventsReplay() throws Exception {
    Files.delete(keyFile);
    var input = request();
    var pending = post(LOGIN, input).getBody();
    var issued = signup(pending.get("signupToken").asString(), first).getBody();
    assertThat(delete(issued)).isEqualTo("manual");
    assertThat(post(LOGIN, input).getStatusCode().value()).isEqualTo(401);
    assertThat(jdbc.queryForObject("select count(*) from apple_revocations", Integer.class))
        .isZero();
    assertThat(signup(ticket(), first).getStatusCode().value()).isEqualTo(201);
  }

  @Test
  void concurrentReplayWithoutSigningKey() throws Exception {
    Files.delete(keyFile);
    var body = request();
    var gate = new CyclicBarrier(2);
    Callable<Integer> action =
        () -> {
          gate.await();
          return post(LOGIN, body).getStatusCode().value();
        };
    try (var pool = Executors.newFixedThreadPool(2)) {
      var a = pool.submit(action);
      var b = pool.submit(action);
      assertThat(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(200, 401);
    }
  }

  @Test
  void rejectedKeyIdRetriesImmediatelyAfterReplacement() throws Exception {
    var issued = signup(ticket(), first).getBody();
    assertThat(delete(issued)).isEqualTo("queued");
    Files.writeString(idFile, "C".repeat(10));
    sweep();
    assertThat(revoked).isNull();
    assertThat(status.pending()).isOne();
    assertThat(status.key().name()).isEqualTo("REJECTED");
    Files.writeString(idFile, "B".repeat(10));
    sweep();
    assertThat(status.pending()).isZero();
    assertThat(revoked).isEqualTo(REFRESH);
    assertThat(status.key().name()).isEqualTo("PRESENT");
  }

  @Test
  void replayReceiptExpiresWithIdentityToken() throws Exception {
    Files.delete(keyFile);
    var body = request();
    String pending = post(LOGIN, body).getBody().get("signupToken").asString();
    var hash = DeviceHashes.digest("nonce:" + claims().get("nonce"));
    clock.set(NOW.plusSeconds(59));
    sweep();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from apple_receipts where event_hash=?", Integer.class, hash))
        .isOne();
    clock.set(NOW.plusSeconds(60));
    sweep();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from apple_receipts where event_hash=?", Integer.class, hash))
        .isZero();
    assertThat(post(LOGIN, body).getStatusCode().value()).isEqualTo(401);
    assertThat(signup(pending, first).getStatusCode().value()).isEqualTo(201);
  }
}
