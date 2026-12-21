package com.haroya.road.moderation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class ProfileReportTest {
  @Autowired JdbcTemplate jdbc;
  @Autowired QueryContracts contracts;
  private RestClient client;
  private DeviceFixture devices;
  private String token;
  private String self;
  private String target;
  private UUID reporter;

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    devices = new DeviceFixture(jdbc);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    var me = register("reporter");
    token = me.path("token").asString();
    reporter = devices.idFor(hash(token));
    self = me.path("mark").asString();
    target = register("target").path("mark").asString();
  }

  @AfterEach
  void cleanup() {
    jdbc.update("DELETE FROM reports WHERE reporter = UUID_TO_BIN(?)", reporter.toString());
    devices.close();
  }

  @Test
  @ExtendWith(OutputCaptureExtension.class)
  void preservesFirstReasonAndPrivateNote(@Autowired TestClock clock, CapturedOutput output)
      throws Exception {
    clock.set(Instant.parse("2026-02-01T12:34:56.123456Z"));
    String secret = "private-note";
    var first = Map.of("reason", "personal", "note", "　" + secret + "\nか\u3099 ");
    assertAccepted(
        contracts.capture("moderation-report-create", () -> post(token, target, first)).value());
    clock.set(Instant.parse("2026-02-02T00:00:00Z"));
    assertAccepted(
        contracts
            .capture(
                "moderation-report-repeat", () -> post(token, target, Map.of("reason", "spam")))
            .value());
    assertRejected(
        post(token, target, Map.of("reason", "spam", "note", secret + "\t")), 400, "report_note");
    assertThat(output.getAll()).doesNotContain(secret);
    assertThat(rows())
        .singleElement()
        .satisfies(
            row ->
                assertThat(row)
                    .containsEntry("kind", "profile")
                    .containsEntry("target", target)
                    .containsEntry("reason", "personal")
                    .containsEntry("note", secret + "\nが")
                    .containsEntry(
                        "created_at", LocalDateTime.parse("2026-02-01T12:34:56.123456")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"spam", "abuse", "personal", "other"})
  void acceptsAppReasonsWithoutNote(String reason) {
    assertAccepted(post(token, target, Map.of("reason", reason)));
    assertThat(rows())
        .singleElement()
        .satisfies(
            row -> assertThat(row).containsEntry("reason", reason).containsEntry("note", null));
  }

  @Test
  void twoReportersCanIndependentlyReportTheSameProfile() throws Exception {
    String other = register("another").path("token").asString();
    UUID otherId = devices.idFor(hash(other));
    try {
      assertAccepted(post(token, target, Map.of("reason", "personal")));
      assertAccepted(post(other, target, "{\"reason\":\"spam\",\"note\":null}"));
      assertThat(rows())
          .singleElement()
          .satisfies(row -> assertThat(row).containsEntry("reason", "personal"));
      assertThat(rows(otherId))
          .singleElement()
          .satisfies(
              row -> assertThat(row).containsEntry("reason", "spam").containsEntry("note", null));
    } finally {
      jdbc.update("DELETE FROM reports WHERE reporter = UUID_TO_BIN(?)", otherId.toString());
    }
  }

  @Test
  void requiresAuthenticationBeforeValidation() throws Exception {
    assertRejected(
        contracts.capture("moderation-report-anonymous", () -> post(null, self, Map.of())).value(),
        401,
        "unauthorized");
    assertRejected(
        contracts
            .capture(
                "moderation-report-unknown-token",
                () -> post(UUID.randomUUID().toString(), target, Map.of("reason", "spam")))
            .value(),
        401,
        "unauthorized");
    assertThat(rows()).isEmpty();
  }

  @Test
  void rejectsSelfAndMissingMarkLikeTheApp() throws Exception {
    for (String mark : List.of(self, "0000000000000000", target + " ")) {
      assertRejected(
          contracts
              .capture(
                  "moderation-report-invalid-target",
                  () -> post(token, mark, Map.of("reason", "spam")))
              .value(),
          400,
          "report_target");
    }
    assertThat(rows()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "{\"reason\":null}",
        "{\"reason\":\"Spam\"}",
        "{\"reason\":\"other \"}",
        "{\"reason\":\"invalid\"}"
      })
  void rejectsMissingAndUnknownReasons(String body) throws Exception {
    assertRejected(
        contracts
            .capture("moderation-report-invalid-reason", () -> post(token, target, body))
            .value(),
        400,
        "report_reason");
    assertThat(rows()).isEmpty();
  }

  @Test
  void checksGraphemeLimitAndControlsBeforeWriting() {
    String max = "🚃".repeat(500);
    for (Object invalid : List.of(max + "a", "x\u0000", "a\rb", 123)) {
      assertRejected(
          post(token, target, Map.of("reason", "other", "note", invalid)), 400, "report_note");
    }
    assertThat(rows()).isEmpty();
    assertAccepted(post(token, target, Map.of("reason", "other", "note", " " + max)));
    assertThat(rows()).singleElement().satisfies(row -> assertThat(row).containsEntry("note", max));
  }

  @Test
  void storesFiveHundredJoinedEmojiAtTheColumnLimitWithoutTruncation() {
    String max = "👩🏾‍❤️‍💋‍👨🏿".repeat(500);
    assertThat(max.codePointCount(0, max.length())).isEqualTo(5000);
    for (String invalid : List.of(max + "\u0301", "x" + "\u0301".repeat(500), "abc\u202edef")) {
      assertRejected(
          post(token, target, Map.of("reason", "other", "note", invalid)), 400, "report_note");
    }
    assertThat(rows()).isEmpty();
    assertAccepted(post(token, target, Map.of("reason", "other", "note", max)));
    assertThat(rows()).singleElement().satisfies(row -> assertThat(row).containsEntry("note", max));
  }

  @Test
  void commonIntakeAppliesTheSameNotePolicy(
      @Autowired ReportIntake intake, @Autowired TransactionTemplate tx) {
    assertThatThrownBy(
            () ->
                tx.executeWithoutResult(
                    status -> intake.accept(reporter, Kind.FLAG, "42", null, "a".repeat(501))))
        .isInstanceOf(ApiException.class)
        .hasMessage("report_note");
    assertThat(rows()).isEmpty();
    tx.executeWithoutResult(
        status -> intake.accept(reporter, Kind.FLAG, "42", null, " か\u3099👨‍👩‍👧‍👦 "));
    assertThat(rows())
        .singleElement()
        .satisfies(row -> assertThat(row).containsEntry("note", "が👨‍👩‍👧‍👦"));
  }

  @Test
  void intakeRequiresAndRollsBackWithCaller(
      @Autowired ReportIntake intake, @Autowired TransactionTemplate tx) throws Exception {
    assertThatThrownBy(() -> intake.accept(reporter, Kind.FLAG, "42", null, "note"))
        .isInstanceOf(IllegalTransactionStateException.class);
    contracts.capture(
        "moderation-report-intake",
        () ->
            tx.execute(
                status -> {
                  intake.accept(reporter, Kind.FLAG, "42", null, "note");
                  status.setRollbackOnly();
                  return true;
                }));
    assertThat(rows()).isEmpty();
  }

  @Test
  void separatesKindsAndTargets(@Autowired ReportIntake intake, @Autowired TransactionTemplate tx) {
    tx.executeWithoutResult(
        status -> {
          intake.accept(reporter, Kind.FLAG, "42", null, null);
          intake.accept(reporter, Kind.CARD, "42", "spam", null);
          intake.accept(reporter, Kind.CARD, "43", "abuse", null);
        });
    assertThat(rows()).hasSize(3);
  }

  @Test
  void unknownReporterFailsAndRollsBackEarlierWrites(
      @Autowired ReportIntake intake, @Autowired TransactionTemplate tx) {
    assertThatThrownBy(
            () ->
                tx.executeWithoutResult(
                    status -> {
                      intake.accept(reporter, Kind.CARD, "42", "spam", null);
                      intake.accept(UUID.randomUUID(), Kind.FLAG, "42", null, null);
                    }))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThat(rows()).isEmpty();
  }

  @RepeatedTest(3)
  @ExtendWith(OutputCaptureExtension.class)
  void concurrentReportsBothSucceedAndStoreOneCompleteSubmission(CapturedOutput output)
      throws Exception {
    var start = new CyclicBarrier(2);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var requests =
          List.of("spam", "abuse").stream()
              .map(
                  reason ->
                      executor.submit(
                          () -> {
                            start.await(10, TimeUnit.SECONDS);
                            return post(
                                token, target, Map.of("reason", reason, "note", "note-" + reason));
                          }))
              .toList();
      for (var request : requests) assertAccepted(request.get(20, TimeUnit.SECONDS));
    }
    assertThat(output.getAll()).doesNotContain("note-spam", "note-abuse");
    assertThat(rows())
        .singleElement()
        .satisfies(
            row -> {
              assertThat(row.get("reason")).isIn("spam", "abuse");
              assertThat(row).containsEntry("note", "note-" + row.get("reason"));
            });
  }

  private List<Map<String, Object>> rows() {
    return rows(reporter);
  }

  private List<Map<String, Object>> rows(UUID reporter) {
    return jdbc.queryForList(
        "SELECT kind,target,reason,note,created_at FROM reports WHERE reporter = UUID_TO_BIN(?)",
        reporter.toString());
  }

  private JsonNode register(String nickname) throws Exception {
    var response =
        client
            .post()
            .uri("/api/devices")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("nickname", nickname))
            .retrieve()
            .toEntity(JsonNode.class);
    assertThat(response.getStatusCode().value()).isEqualTo(201);
    var issued = response.getBody();
    devices.track(hash(issued.path("token").asString()));
    return issued;
  }

  private static byte[] hash(String token) throws Exception {
    return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
  }

  private ResponseEntity<String> post(String credential, String mark, Object body) {
    var request =
        client
            .post()
            .uri("/api/people/{mark}/reports", mark)
            .contentType(MediaType.APPLICATION_JSON);
    if (credential != null) request.headers(headers -> headers.setBearerAuth(credential));
    return request.body(body).retrieve().toEntity(String.class);
  }

  private static void assertAccepted(ResponseEntity<String> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(204);
    assertThat(response.getBody()).isNull();
  }

  private static void assertRejected(ResponseEntity<String> response, int status, String error) {
    assertThat(response.getStatusCode().value()).isEqualTo(status);
    assertThat(response.getBody()).isEqualTo("{\"error\":\"" + error + "\"}");
  }
}
