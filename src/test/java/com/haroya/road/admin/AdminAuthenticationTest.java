package com.haroya.road.admin;

import static com.haroya.road.admin.VirtualPasskey.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;

@IntegrationTest
@TestPropertySource(
    properties = {
      "road.admin.enabled=true",
      "road.admin.host=admin.test",
      "road.admin.internal-port=0",
      "road.admin.approval-dir=build/approval-test"
    })
class AdminAuthenticationTest {
  private static final AtomicLong TIME = new AtomicLong();
  private final Instant start =
      Instant.parse("2026-01-01T00:00:00Z").plusSeconds(TIME.addAndGet(3600));
  @Autowired ServletWebServerApplicationContext context;
  @LocalServerPort int port;
  @Autowired TestClock clock;
  @Autowired JdbcTemplate jdbc;
  @Autowired QueryContracts queries;
  @MockitoSpyBean AuditTrail audit;
  @Autowired AdminAuthentication authService;
  @Autowired SshApprovals approvals;

  int internal() {
    return Arrays.stream(
            ((TomcatWebServer) context.getWebServer()).getTomcat().getService().findConnectors())
        .mapToInt(Connector::getLocalPort)
        .filter(p -> p != port)
        .findFirst()
        .orElseThrow();
  }

  class Browser {
    final boolean inside;
    String cookie = "", csrf = "", origin;
    String contract;
    int status;

    Browser(boolean inside) throws Exception {
      this.inside = inside;
      origin = inside ? INTERNAL : PUBLIC;
      page();
    }

    Browser measure(String name) {
      contract = "admin-" + name;
      return this;
    }

    void page() throws Exception {
      var html = exchange(inside ? "/enroll" : "/admin/login", null, 200);
      var matcher = Pattern.compile("name=\"csrf\" content=\"([^\"]+)\"").matcher(html);
      assertThat(matcher.find()).isTrue();
      csrf = matcher.group(1);
    }

    JsonNode options(String path) throws Exception {
      var data = JSON.readTree(exchange(path + "/options", "{}", 200));
      assertThat(
              data.at(
                      path.endsWith("register")
                          ? "/authenticatorSelection/userVerification"
                          : "/userVerification")
                  .asString())
          .isEqualTo("required");
      return data;
    }

    String exchange(String path, String body, int expected) throws Exception {
      boolean form =
          body != null && (path.equals("/enroll/approve") || path.equals("/admin/logout"));
      if (form && !body.startsWith("_csrf=")) body += "&_csrf=" + csrf;
      String headers =
          (body == null ? "GET " : "POST ")
              + path
              + " HTTP/1.0\r\nHost: "
              + HOST
              + (inside ? ":8443" : "")
              + "\r\nCookie: "
              + cookie
              + "\r\nConnection: close\r\n";
      String request =
          headers
              + (body == null
                  ? "\r\n"
                  : "Origin: "
                      + origin
                      + (form ? "" : "\r\nX-CSRF-TOKEN: " + csrf)
                      + "\r\nContent-Type: "
                      + (form ? "application/x-www-form-urlencoded" : "application/json")
                      + "\r\nContent-Length: "
                      + body.getBytes(UTF_8).length
                      + "\r\n\r\n"
                      + body);
      var result =
          contract == null ? send(request) : queries.capture(contract, () -> send(request)).value();
      contract = null;
      status = result.getStatusCode().value();
      if (expected != 0) assertThat(status).as(path).isEqualTo(expected);
      assertThat(result.getHeaders().getCacheControl()).contains("no-store");
      assertThat(result.getHeaders().getFirst("Content-Security-Policy"))
          .contains("frame-ancestors 'none'");
      assertThat(result.getHeaders().getFirst("Referrer-Policy")).isEqualTo("no-referrer");
      for (String c : result.getHeaders().getOrEmpty("Set-Cookie")) {
        assertThat(c)
            .startsWith(inside ? "__Host-enroll=" : "__Host-admin=")
            .contains("Secure", "HttpOnly", "SameSite=Strict", "Path=/")
            .doesNotContain("Domain");
        cookie = c.split(";")[0];
      }
      return result.getBody();
    }

    ResponseEntity<String> send(String request) throws Exception {
      try (var socket = new Socket("localhost", inside ? internal() : port)) {
        socket.setSoTimeout(10000);
        socket.getOutputStream().write(request.getBytes(UTF_8));
        String[] response =
            new String(socket.getInputStream().readAllBytes(), UTF_8).split("\r\n\r\n", 2);
        var result = ResponseEntity.status(Integer.parseInt(response[0].split(" ")[1]));
        response[0]
            .lines()
            .skip(1)
            .forEach(
                line -> {
                  int colon = line.indexOf(':');
                  result.header(line.substring(0, colon), line.substring(colon + 1).trim());
                });
        return result.body(response[1]);
      }
    }

    void approve(String form, int expected) throws Exception {
      exchange("/enroll/approve", form, expected);
    }
  }

  String issue(String purpose) throws Exception {
    String id = UUID.randomUUID().toString();
    String secret = UUID.randomUUID().toString();
    Path dir = Files.createDirectories(Path.of("build/approval-test"));
    Files.writeString(
        dir.resolve(id),
        purpose
            + " "
            + clock.instant().getEpochSecond()
            + " "
            + HexFormat.of().formatHex(hash(secret.getBytes(UTF_8))));
    return "purpose=" + purpose + "&approval=" + id + "." + secret;
  }

  @Test
  void csrfOriginAndRate() throws Exception {
    clock.set(start);
    var browser = new Browser(false);
    var saved = browser.csrf;
    browser.csrf = "";
    browser.exchange("/admin/auth/options", "{}", 403);
    browser.csrf = saved;
    browser.origin = INTERNAL;
    browser.exchange("/admin/auth/options", "{}", 403);
    browser.origin = PUBLIC;
    browser.csrf = "";
    for (int i = 0; i < 9; i++) browser.exchange("/admin/auth/options", "{}", i == 8 ? 429 : 403);
  }

  @Test
  void lifecycle() throws Exception {

    clock.set(start);
    var first = new Browser(true);
    var other = new Browser(true);
    var expired = issue("INITIAL");
    clock.set(start.plusSeconds(300));
    first.page();
    other.page();
    assertThat(first.exchange("/enroll/approve", expired, 403))
        .contains("승인값을 확인")
        .doesNotContain(expired.split("approval=")[1]);
    var form = issue("INITIAL");
    var gate = new CyclicBarrier(2);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var one =
          pool.submit(
              () -> {
                gate.await();
                return race(first, form);
              });
      var two =
          pool.submit(
              () -> {
                gate.await();
                return race(other, form);
              });
      assertThat(List.of(one.get(), two.get())).containsExactlyInAnyOrder(200, 403);
      if (one.get() != 200) first.cookie = other.cookie;
    }
    first.page();
    first.approve(form, 403);
    var duplicate = issue("INITIAL");
    first.approve(duplicate, 403);
    approvals.discard(approvals.verify("INITIAL", duplicate.split("approval=")[1]));
    first.exchange("/enroll/passkey.js", null, 200);
    first.exchange("/enroll/auth.css", null, 200);
    first.exchange("/admin/assets/auth.css", null, 404);
    first.exchange("/admin/login", null, 404);
    var key = new VirtualPasskey();
    first.exchange(
        "/enroll/register/verify",
        key.answer(first.options("/enroll/register"), PUBLIC, true),
        403);
    first.exchange(
        "/enroll/register/verify",
        key.answer(first.options("/enroll/register"), INTERNAL, false),
        403);

    var options = first.measure("create-options").options("/enroll/register");
    String create = key.answer(options, INTERNAL, true);
    first.measure("register").exchange("/enroll/register/verify", create, 204);
    first.exchange("/enroll/register/verify", create, 403);
    var login = new Browser(false);
    login.exchange("/admin/auth/options", "{}", 403);
    login.exchange("/enroll", null, 404);
    login.exchange("/admin/assets/passkey.js", null, 200);
    login.exchange("/admin/assets/auth.css", null, 200);
    login.exchange("/enroll/auth.css", null, 404);
    var original = login.cookie;
    login.cookie = first.cookie.replace("__Host-enroll", "__Host-admin");
    login.exchange("/admin/auth/options", "{}", 403);
    login.cookie = original;

    clock.set(start.plusSeconds(301));
    var check = first.options("/enroll/confirm");
    first
        .measure("confirm")
        .exchange("/enroll/confirm/verify", key.answer(check, INTERNAL, true), 204);
    String auth = "/admin/auth";
    var challenge = login.measure("login-options").options(auth);
    assertThat(challenge.path("allowCredentials").size()).isZero();
    String assertion = key.answer(challenge, PUBLIC, true);
    login.exchange(auth + "/verify", key.answer(challenge, INTERNAL, true), 403);
    login.exchange(auth + "/verify", assertion, 403);
    login.exchange(auth + "/verify", key.answer(login.options(auth), PUBLIC, false), 403);
    var realHandle = key.handle;
    key.handle = encode(new byte[32]);
    login.exchange(auth + "/verify", key.answer(login.options(auth), PUBLIC, true), 403);
    key.handle = realHandle;
    key.rp = "other.test";
    login.exchange(auth + "/verify", key.answer(login.options(auth), PUBLIC, true), 403);
    key.rp = HOST;
    assertion = key.answer(login.options(auth), PUBLIC, true);
    clock.set(start.plusSeconds(391));
    login.exchange(auth + "/verify", assertion, 403);
    String before = login.cookie, token = login.csrf;
    var valid = key.answer(login.options(auth), PUBLIC, true);
    login.measure("login").exchange(auth + "/verify", valid, 204);
    login.page();
    assertThat(login.cookie).isNotEqualTo(before);
    assertThat(login.csrf).isNotEqualTo(token);
    var target =
        JSON.writeValueAsString(new AdminSession.Target(UUID.randomUUID(), 3L, "RESTORE", "SAFE"));
    var current = login.csrf;
    login.csrf = token;
    login.exchange("/admin/reauth/options", target, 403);
    login.csrf = current;

    clock.set(start.plusSeconds(392));
    var reauth = JSON.readTree(login.exchange("/admin/reauth/options", target, 200));
    login.measure("reauth").exchange("/admin/reauth/verify", key.answer(reauth, PUBLIC, true), 204);
    var parallel = new Browser(false);
    parallel.cookie = login.cookie;
    parallel.csrf = login.csrf;
    var concurrentAnswer =
        key.answer(
            JSON.readTree(login.exchange("/admin/reauth/options", target, 200)), PUBLIC, true);
    var barrier = new CyclicBarrier(2);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var tasks =
          List.of(login, parallel).stream()
              .map(
                  tab ->
                      pool.submit(
                          () -> {
                            barrier.await();
                            tab.exchange("/admin/reauth/verify", concurrentAnswer, 0);
                            return tab.status;
                          }))
              .toList();
      assertThat(List.of(tasks.getFirst().get(), tasks.getLast().get()))
          .containsExactlyInAnyOrder(204, 403);
    }
    var stale = new Browser(false);
    var staleAnswer = key.answer(stale.options(auth), PUBLIC, true);
    rollbackRecovery();
    var recovery = new Browser(true);
    recovery.measure("recover").approve(issue("RECOVER"), 200);
    login.exchange("/admin/logout", "_csrf=" + login.csrf, 403);
    stale.exchange(auth + "/verify", staleAnswer, 403);
    recovery.page();
    var lost = new VirtualPasskey();
    recovery.exchange(
        "/enroll/register/verify",
        lost.answer(recovery.options("/enroll/register"), INTERNAL, true),
        204);

    var resumed = new Browser(true);
    resumed.approve(issue("RECOVER"), 200);
    resumed.page();
    recovery.exchange("/enroll/register/options", "{}", 403);
    var next = new VirtualPasskey();
    resumed.exchange(
        "/enroll/register/verify",
        next.answer(resumed.options("/enroll/register"), INTERNAL, true),
        204);
    resumed.exchange(
        "/enroll/confirm/verify",
        next.answer(resumed.options("/enroll/confirm"), INTERNAL, true),
        204);
    assertThat(next.handle).isEqualTo(key.handle);
    var fresh = new Browser(false);
    fresh.exchange(auth + "/verify", key.answer(fresh.options(auth), PUBLIC, true), 403);
    fresh.exchange(auth + "/verify", next.answer(fresh.options(auth), PUBLIC, true), 204);
    fresh.page();
    for (int i = 0; i < 3; i++) {
      var extra = new Browser(false);
      extra.exchange(
          auth + "/verify", next.answer(extra.options(auth), PUBLIC, true), i == 2 ? 429 : 204);
    }
    assertThat(
            jdbc.queryForObject(
                "select count(*) from admin_audit where action='LOGIN' and outcome='AUTHENTICATED'",
                Integer.class))
        .isEqualTo(4);
    clock.set(start.plusSeconds(452));
    rejectMissingOrInvalidRestoreTargets(fresh);
    fresh.measure("logout").exchange("/admin/logout", "_csrf=" + fresh.csrf, 303);
    fresh.exchange("/admin/logout", "_csrf=" + fresh.csrf, 403);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from admin_audit where action='APPROVE' and reason='INITIAL'",
                Integer.class))
        .isOne();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from admin_audit where action='REAUTH' and outcome='VERIFIED'",
                Integer.class))
        .isEqualTo(2);
    assertThat(jdbc.queryForObject("select count(*) from admin_credentials", Integer.class))
        .isEqualTo(2);
    assertThat(
            jdbc.queryForObject("select max(signature_count) from admin_credentials", Long.class))
        .isZero();
  }

  int race(Browser browser, String form) throws Exception {
    browser.approve(form, 0);
    return browser.status;
  }

  void rollbackRecovery() throws Exception {
    var approval = approvals.verify("RECOVER", issue("RECOVER").split("approval=")[1]);
    var before = jdbc.queryForMap("select generation,state from admin_operator where id=1");
    doThrow(IllegalStateException.class)
        .when(audit)
        .persist(eq(approval.id), eq("APPROVE"), anyString(), anyString(), anyString());
    assertThatThrownBy(() -> authService.approve(approval))
        .isInstanceOf(IllegalStateException.class);
    assertThat(jdbc.queryForMap("select generation,state from admin_operator where id=1"))
        .isEqualTo(before);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from admin_approvals where id=?", Integer.class, approval.id))
        .isZero();
    approvals.discard(approval);
  }

  @Test
  void wrongPurposeConsumesFailureBudget() throws Exception {
    var secret = issue("INITIAL").split("approval=")[1];
    for (int i = 0; i < 5; i++)
      assertThatThrownBy(() -> approvals.verify("RECOVER", secret))
          .isInstanceOf(Operator.Denied.class);
    assertThatThrownBy(() -> approvals.verify("INITIAL", secret))
        .isInstanceOf(Operator.Denied.class);
  }

  void rejectMissingOrInvalidRestoreTargets(Browser browser) throws Exception {
    var target =
        JSON.createObjectNode()
            .put("caseNumber", UUID.randomUUID().toString())
            .put("version", 0)
            .put("action", "RESTORE")
            .put("reason", "SAFE");
    browser.exchange("/admin/reauth/options", "null", 403);
    for (var invalid :
        List.of(
            target.deepCopy().putNull("caseNumber"),
            target.deepCopy().putNull("version"),
            target.deepCopy().put("version", -1),
            target.deepCopy().put("action", "HIDE"),
            target.deepCopy().putNull("reason"),
            target.deepCopy().put("reason", ""),
            target.deepCopy().put("reason", "unsafe"),
            target.deepCopy().put("reason", "A".repeat(41)))) {
      browser.exchange("/admin/reauth/options", invalid.toString(), 403);
    }
    browser.exchange("/admin/reauth/options", target.put("reason", "A".repeat(40)).toString(), 200);
  }

  @Test
  void internalHostForwardingHeadersAndQueryStringsAreRejectedBeforeEnrollment() throws Exception {
    clock.set(start);
    var browser = new Browser(true);
    for (var header :
        List.of(
            "Host: other.test",
            "Host: admin.test\r\nForwarded: host=admin.test",
            "Host: admin.test\r\nX-Forwarded-Host: admin.test",
            "Host: admin.test\r\nX-Forwarded-Port: 8443")) {
      var response = browser.send("GET /enroll HTTP/1.0\r\n" + header + "\r\n\r\n");
      assertThat(response.getStatusCode().value()).as(header).isEqualTo(404);
      assertThat(response.getHeaders().getOrEmpty("Set-Cookie")).isEmpty();
    }
    browser.exchange("/enroll?purpose=INITIAL", null, 404);
  }

  @Test
  void anonymousSessionsCannotRegisterOrReauthenticate() throws Exception {
    clock.set(start);
    var inside = new Browser(true);
    inside.exchange("/enroll/register/options", "{}", 403);
    var outside = new Browser(false);
    outside.exchange("/admin/reauth/options", "{}", 403);
    outside.exchange("/admin/logout", "", 403);
  }

  @Test
  void fifthEnrollmentSessionMustWaitForAnonymousExpiry() throws Exception {
    clock.set(start);
    var browser = new Browser(true);
    for (int i = 1; i < 4; i++) new Browser(true);
    var result = browser.send("GET /enroll HTTP/1.0\r\nHost: admin.test\r\n\r\n");
    assertThat(result.getStatusCode().value()).isEqualTo(429);
    assertThat(result.getHeaders().getFirst("Retry-After")).isEqualTo("60");
    clock.set(start.plusSeconds(120));
    browser.cookie = "";
    browser.page();
    assertThat(browser.cookie).startsWith("__Host-enroll=");
  }

  @Test
  void missingMalformedAndUnknownApprovalsAreDenied() throws Exception {
    clock.set(start);
    var browser = new Browser(true);
    browser.approve("purpose=INITIAL", 403);
    browser.approve("purpose=INITIAL&approval=invalid", 403);
    browser.approve("purpose=INITIAL&approval=" + UUID.randomUUID() + "." + UUID.randomUUID(), 403);
  }

  @Test
  void malformedApprovalFileIsDeniedWithoutConsumption() throws Exception {
    var value = issue("INITIAL").split("approval=")[1];
    var file = Path.of("build/approval-test", value.substring(0, 36));
    try {
      Files.writeString(file, "INITIAL");
      assertThatThrownBy(() -> approvals.verify("INITIAL", value))
          .isInstanceOf(Operator.Denied.class);
      assertThat(Files.readString(file)).isEqualTo("INITIAL");
    } finally {
      Files.deleteIfExists(file);
    }
  }

  @Test
  void wrongSecretCountsAsFailureButCorrectSecretStillWorksAt299Seconds() throws Exception {
    clock.set(start);
    var value = issue("INITIAL").split("approval=")[1];
    var wrong = value.substring(0, 37) + UUID.randomUUID();
    for (int i = 0; i < 4; i++) {
      assertThatThrownBy(() -> approvals.verify("INITIAL", wrong))
          .isInstanceOf(Operator.Denied.class);
    }
    clock.set(start.plusSeconds(299));
    var approval = approvals.verify("INITIAL", value);
    assertThat(approval.consumedAt).isEqualTo(start);
    assertThat(Files.readString(Path.of("build/approval-test", approval.id))).endsWith(" 4");
    approvals.discard(approval);
  }

  @Test
  void futureApprovalIsRemovedEvenIfRetriedAtIssueTime() throws Exception {
    clock.set(start.plusSeconds(1));
    var value = issue("INITIAL").split("approval=")[1];
    clock.set(start);
    assertThatThrownBy(() -> approvals.verify("INITIAL", value))
        .isInstanceOf(Operator.Denied.class);
    clock.set(start.plusSeconds(1));
    assertThatThrownBy(() -> approvals.verify("INITIAL", value))
        .isInstanceOf(Operator.Denied.class);
  }
}
