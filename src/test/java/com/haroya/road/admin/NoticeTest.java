package com.haroya.road.admin;

import static com.haroya.road.admin.VirtualPasskey.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.push.api.Notices;
import com.haroya.road.support.IntegrationTest;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

@IntegrationTest
@TestPropertySource(
    properties = {
      "road.admin.enabled=true",
      "road.admin.host=admin.test",
      "road.admin.internal-port=0",
      "road.admin.approval-dir=build/approval-test"
    })
class NoticeTest extends AdminWebTest {
  record Push(String host, String token, Map<String, String> headers, JsonNode body) {}

  static final List<Push> pushes = new CopyOnWriteArrayList<>();
  static final Map<String, Deque<String>> replies = new ConcurrentHashMap<>();
  static HttpServer server;
  static Path key;
  @Autowired Notices notices;
  final List<UUID> people = new ArrayList<>();
  final List<String> tokens = new ArrayList<>();
  final List<String> written = new ArrayList<>();
  VirtualPasskey passkey;
  Browser browser;

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry registry) throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    for (String host : List.of("production", "sandbox"))
      server.createContext(
          "/" + host + "/3/device/",
          exchange -> {
            try (exchange) {
              String path = exchange.getRequestURI().getPath();
              String token = path.substring(path.lastIndexOf('/') + 1);
              var headers = new ConcurrentHashMap<String, String>();
              exchange
                  .getRequestHeaders()
                  .forEach((name, value) -> headers.put(name.toLowerCase(), value.getFirst()));
              pushes.add(
                  new Push(
                      host,
                      token,
                      headers,
                      JSON.readTree(exchange.getRequestBody().readAllBytes())));
              var next = replies.getOrDefault(token, new ArrayDeque<>()).poll();
              int status = next == null ? 200 : Integer.parseInt(next.split(" ")[0]);
              byte[] body =
                  next == null
                      ? new byte[0]
                      : ("{\"reason\":\"" + next.split(" ")[1] + "\"}").getBytes(UTF_8);
              exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
              exchange.getResponseBody().write(body);
            }
          });
    server.setExecutor(command -> Thread.startVirtualThread(command));
    server.start();
    String base = "http://127.0.0.1:" + server.getAddress().getPort();
    registry.add("push.production", () -> base + "/production");
    registry.add("push.sandbox", () -> base + "/sandbox");
    var generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(new ECGenParameterSpec("secp256r1"));
    key = Files.createTempDirectory(Path.of("build"), "push-").resolve("signing.p8");
    Files.writeString(
        key,
        "-----BEGIN PRIVATE KEY-----\n"
            + Base64.getMimeEncoder()
                .encodeToString(generator.generateKeyPair().getPrivate().getEncoded())
            + "\n-----END PRIVATE KEY-----");
    registry.add("APPLE_PRIVATE_KEY_FILE", () -> key.toString());
    registry.add("APPLE_TEAM_ID", () -> "A".repeat(10));
    registry.add("APPLE_KEY_ID", () -> "B".repeat(10));
    registry.add("APPLE_BUNDLE_ID", () -> "com.example.push");
  }

  @AfterAll
  static void stop() throws IOException {
    server.stop(0);
    Files.deleteIfExists(key);
    Files.deleteIfExists(key.getParent());
  }

  @BeforeEach
  void setup() throws Exception {
    pushes.clear();
    replies.clear();
    clock.set(start);
    var inside = new Browser(true);
    inside.approve(
        issue(
            "NEW"
                    .equals(
                        jdbc.queryForObject(
                            "select state from admin_operator where id=1", String.class))
                ? "INITIAL"
                : "RECOVER"),
        200);
    inside.page();
    passkey = new VirtualPasskey();
    for (String path : List.of("/enroll/register", "/enroll/confirm"))
      inside.exchange(path + "/verify", passkey.answer(inside.options(path), INTERNAL, true), 204);
    browser = new Browser(false);
    browser.exchange(
        "/admin/auth/verify", passkey.answer(browser.options("/admin/auth"), PUBLIC, true), 204);
    browser.page();
  }

  @AfterEach
  void cleanup() {
    for (String token : tokens) jdbc.update("delete from push_devices where token=?", token);
    for (String id : written) jdbc.update("delete from push_notices where id=?", id);
    for (var id : people) jdbc.update("delete from devices where id=uuid_to_bin(?)", id.toString());
  }

  static String token(int number) {
    return "%064x".formatted(number);
  }

  String person(String nickname) {
    var id = UUID.randomUUID();
    people.add(id);
    String bearer = UUID.randomUUID().toString();
    jdbc.update(
        "insert into devices(id,token_hash,nickname,nickname_key,mark,created_at) values(uuid_to_bin(?),unhex(sha2(?,256)),?,?,?,utc_timestamp())",
        id.toString(),
        bearer,
        nickname,
        nickname.toLowerCase(),
        id.toString().replace("-", "").substring(0, 16));
    return bearer;
  }

  int call(HttpMethod method, String bearer, Object body) {
    return call(method, "/api/push", bearer, body);
  }

  int call(HttpMethod method, String path, String bearer, Object body) {
    var request =
        RestClient.builder()
            .defaultStatusHandler(HttpStatusCode::isError, (q, r) -> {})
            .build()
            .method(method)
            .uri("http://localhost:" + port + path)
            .contentType(MediaType.APPLICATION_JSON)
            .body(body);
    if (bearer != null) request.headers(h -> h.setBearerAuth(bearer));
    clock.set(clock.instant().plusSeconds(2));
    return request.retrieve().toBodilessEntity().getStatusCode().value();
  }

  void subscribe(String bearer, int number, boolean sandbox) {
    tokens.add(token(number));
    assertThat(call(HttpMethod.PUT, bearer, Map.of("token", token(number), "sandbox", sandbox)))
        .isEqualTo(204);
  }

  String write(String title, String body, String link) throws Exception {
    browser.exchange(
        "/admin/notices",
        "title=" + encode(title) + "&body=" + encode(body) + "&link=" + encode(link),
        303);
    String path = browser.response.getHeaders().getFirst("Location");
    written.add(path.substring(path.lastIndexOf('/') + 1));
    return path;
  }

  static String encode(String value) {
    return URLEncoder.encode(value, UTF_8);
  }

  void confirm(String path) throws Exception {
    var target =
        new AdminSession.Target(
            UUID.fromString(path.substring(path.lastIndexOf('/') + 1)), 0L, "SEND", "NOTICE");
    var options =
        JSON.readTree(
            browser.exchange("/admin/reauth/options", JSON.writeValueAsString(target), 200));
    browser.exchange("/admin/reauth/verify", passkey.answer(options, PUBLIC, true), 204);
  }

  Notices.Item deliver(String path) throws Exception {
    var id = UUID.fromString(path.substring(path.lastIndexOf('/') + 1));
    ReflectionTestUtils.invokeMethod(context.getBean("pushSender"), "poll");
    for (int i = 0; i < 200; i++) {
      var item = notices.find(id).orElseThrow();
      if (item.finishedAt() != null) return item;
      Thread.sleep(100);
    }
    throw new AssertionError("not delivered");
  }

  static final String SEND = "version=0&action=SEND&reason=NOTICE";

  @Test
  void writesTestsOnOnePhoneThenSendsToEveryoneOnce() throws Exception {
    String mine = person("operator");
    subscribe(mine, 1, true);
    subscribe(null, 2, false);
    subscribe(null, 3, false);
    subscribe(null, 4, false);
    replies.put(token(3), new ArrayDeque<>(List.of("410 Unregistered")));
    replies.put(token(4), new ArrayDeque<>(List.of("503 ServiceUnavailable")));

    String path = write("横手のかまくら", "2月12日と13日 <横手駅>", "festival:yokote");
    assertThat(browser.exchange(path, null, 200))
        .contains("横手のかまくら", "&lt;横手駅&gt;", "4대에 보내기", "보내기 전");

    assertThat(browser.exchange(path + "/test", "nickname=nobody", 200)).contains("폰이 없습니다");
    assertThat(pushes).isEmpty();
    assertThat(browser.exchange(path + "/test", "nickname=Operator", 200)).contains("보냈습니다");
    assertThat(pushes).hasSize(1);
    var test = pushes.getFirst();
    assertThat(test.host()).isEqualTo("sandbox");
    assertThat(test.token()).isEqualTo(token(1));
    assertThat(test.body().at("/aps/alert/title").asString()).isEqualTo("横手のかまくら");
    assertThat(test.body().path("link").asString()).isEqualTo("festival:yokote");
    assertThat(test.headers())
        .containsEntry("apns-topic", "com.example.push")
        .containsEntry("apns-push-type", "alert");
    assertThat(test.headers().get("authorization")).matches("bearer [^.]+[.][^.]+[.][^.]+");
    pushes.clear();

    browser.exchange(path + "/send", SEND, 403);
    browser = again();
    confirm(path);
    browser.exchange(path + "/send", SEND, 303);
    confirm(path);
    browser.exchange(path + "/send", SEND, 409);
    var item = deliver(path);
    assertThat(item.state()).isEqualTo(Notices.State.SENT);
    assertThat(List.of(item.sent(), item.failed(), item.removed())).containsExactly(3, 0, 1);
    assertThat(pushes.stream().map(Push::token))
        .containsExactlyInAnyOrder(token(1), token(2), token(3), token(4), token(4));
    assertThat(notices.subscribers()).isEqualTo(3);
    assertThat(browser.exchange(path, null, 200)).contains("보냄 3").doesNotContain("/send");
    assertThat(browser.exchange("/admin/notices", null, 200)).contains("横手のかまくら", "받을 폰 3대");
    assertThat(
            jdbc.queryForList(
                "select action from admin_audit where target_ref=? order by occurred_at,action",
                String.class,
                path.substring(path.lastIndexOf('/') + 1)))
        .contains("NOTICE_WRITE", "NOTICE_TEST", "NOTICE_SEND");
  }

  Browser again() throws Exception {
    var next = new Browser(false);
    next.exchange(
        "/admin/auth/verify", passkey.answer(next.options("/admin/auth"), PUBLIC, true), 204);
    next.page();
    return next;
  }

  @Test
  void stopsWhenAppleRejectsTheKeyAndKeepsEveryPhone() throws Exception {
    subscribe(null, 5, false);
    replies.put(token(5), new ArrayDeque<>(List.of("403 InvalidProviderToken")));
    String path = write("t", "b", "");
    confirm(path);
    browser.exchange(path + "/send", SEND, 303);
    assertThat(deliver(path).state()).isEqualTo(Notices.State.STOPPED);
    assertThat(notices.subscribers()).isOne();
    assertThat(browser.exchange(path, null, 200)).contains("멈췄습니다");
  }

  @Test
  void phonesAddedAfterSendingStartsAreLeftOut() throws Exception {
    subscribe(null, 6, false);
    String path = write("t", "b", "");
    var id = UUID.fromString(path.substring(path.lastIndexOf('/') + 1));
    assertThat(notices.start(id)).isTrue();
    subscribe(null, 7, false);
    assertThat(deliver(path).sent()).isOne();
    assertThat(pushes.stream().map(Push::token)).containsExactly(token(6));
  }

  @Test
  void registrationFollowsTheAccountAndCanBeRemoved() {
    String first = person("first");
    subscribe(first, 8, false);
    subscribe(null, 8, true);
    assertThat(jdbc.queryForMap("select sandbox, device is null as anonymous from push_devices"))
        .hasToString("{sandbox=true, anonymous=1}");
    subscribe(first, 8, false);
    subscribe(null, 9, false);
    jdbc.update("delete from devices where id=uuid_to_bin(?)", people.getFirst().toString());
    assertThat(notices.subscribers()).isOne();
    assertThat(call(HttpMethod.DELETE, null, Map.of("token", token(9)))).isEqualTo(204);
    assertThat(call(HttpMethod.DELETE, null, Map.of("token", token(9)))).isEqualTo(204);
    assertThat(notices.subscribers()).isZero();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "ABCD", "../x", "0"})
  void rejectsMalformedTokens(String token) {
    assertThat(call(HttpMethod.PUT, null, Map.of("token", token, "sandbox", false))).isEqualTo(400);
    assertThat(call(HttpMethod.DELETE, null, Map.of("token", token))).isEqualTo(400);
  }

  int askCard(Object token) {
    return call(
        HttpMethod.POST, "/api/rides/question", null, Map.of("token", token, "sandbox", true));
  }

  @Test
  void anEmptyRideCardIsStartedOncePerPhoneAndNothingIsKept() {
    String phone = "ab".repeat(128);
    assertThat(askCard(phone)).isEqualTo(204);
    assertThat(pushes).hasSize(1);
    var push = pushes.getFirst();
    assertThat(push.host()).isEqualTo("sandbox");
    assertThat(push.token()).isEqualTo(phone);
    assertThat(push.headers())
        .containsEntry("apns-topic", "com.example.push.push-type.liveactivity")
        .containsEntry("apns-push-type", "liveactivity")
        .containsEntry("apns-priority", "10")
        .containsEntry(
            "apns-expiration", Long.toString(clock.instant().plusSeconds(30).getEpochSecond()));
    var aps = push.body().path("aps");
    assertThat(aps.path("event").asString()).isEqualTo("start");
    assertThat(aps.path("attributes-type").asString()).isEqualTo("RideActivityAttributes");
    assertThat(aps.path("timestamp").asLong()).isEqualTo(clock.instant().getEpochSecond());
    assertThat(aps.at("/attributes/started").asLong())
        .isEqualTo(clock.instant().getEpochSecond() - 978_307_200L);
    assertThat(aps.path("content-state"))
        .isEqualTo(
            JSON.readTree(
                "{\"phase\":\"asking\",\"from\":\"\",\"color\":\"8A8F98\",\"progress\":0}"));
    assertThat(aps.at("/alert/title").asString()).isEqualTo("乗車中ですか");
    assertThat(jdbc.queryForObject("select count(*) from push_devices", Integer.class)).isZero();

    assertThat(askCard(phone)).isEqualTo(429);
    clock.set(clock.instant().plusSeconds(300));
    assertThat(askCard(phone)).isEqualTo(204);
    assertThat(pushes).hasSize(2);
  }

  @Test
  void theCardForTheWalkToAStationDoesNotAskAboutARide() {
    var order = Map.of("token", token(21), "sandbox", true, "kind", "station");
    assertThat(call(HttpMethod.POST, "/api/rides/question", null, order)).isEqualTo(204);
    var aps = pushes.getFirst().body().path("aps");
    assertThat(aps.at("/alert/title").asString()).isEqualTo("近くの駅");
    assertThat(aps.path("content-state"))
        .isEqualTo(
            JSON.readTree(
                "{\"phase\":\"asking\",\"from\":\"\",\"color\":\"8A8F98\",\"progress\":0,"
                    + "\"setout\":{\"station\":\"\",\"minutes\":0,\"trains\":[]}}"));
    assertThat(askCard(token(21))).isEqualTo(429);
    var unknown = Map.of("token", token(22), "sandbox", true, "kind", "weather");
    assertThat(call(HttpMethod.POST, "/api/rides/question", null, unknown)).isEqualTo(400);
  }

  @Test
  void aRideCardAppleRefusesIsReportedSoThePhoneCanAskItself() {
    replies.put(token(20), new ArrayDeque<>(List.of("410 Unregistered")));
    assertThat(askCard(token(20))).isEqualTo(502);
    for (String token : List.of("", "ABCD", "../x", "0")) assertThat(askCard(token)).isEqualTo(400);
    assertThat(pushes).hasSize(1);
  }

  @Test
  void rejectsBadTextAndUnknownScreens() throws Exception {
    browser.exchange("/admin/notices", "title=&body=b&link=", 400);
    browser.exchange("/admin/notices", "title=t&body=" + "b".repeat(201) + "&link=", 400);
    browser.exchange("/admin/notices", "title=t&body=b&link=festival%3Anone", 400);
    browser.exchange("/admin/notices", "title=t&body=b&link=&extra=1", 400);
    assertThat(jdbc.queryForObject("select count(*) from push_notices", Integer.class)).isZero();
    new Browser(false).exchange("/admin/notices", null, 403);
  }
}
