package com.haroya.road.moderation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.api.ProfileReview;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.moderation.api.CaseActions;
import com.haroya.road.moderation.api.CaseActions.Decision;
import com.haroya.road.moderation.api.CaseQuery;
import com.haroya.road.moderation.api.CaseQuery.HiddenBy;
import com.haroya.road.moderation.api.CaseQuery.Queue;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.moderation.fixture.ReportFixture;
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
  @Autowired CaseQuery cases;
  @Autowired CaseActions actions;
  @Autowired ProfileReview profiles;
  @Autowired TransactionTemplate transactions;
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
    ReportFixture.cleanup(jdbc, reporter);
    jdbc.update("delete from reports where kind='profile' and target=?", target);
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

  @RepeatedTest(3)
  void thirdAndFourthReportsHideOnceAndRetryKeepsTheVersion() throws Exception {
    var second = register("second").path("token").asString();
    var third = register("third").path("token").asString();
    var fourth = register("fourth").path("token").asString();
    for (var credential : List.of(token, second)) {
      assertAccepted(post(credential, target, Map.of("reason", "spam")));
    }
    var barrier = new CyclicBarrier(2);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var calls =
          List.of(third, fourth).stream()
              .map(
                  credential ->
                      pool.submit(
                          () -> {
                            barrier.await(10, TimeUnit.SECONDS);
                            return post(credential, target, Map.of("reason", "personal"));
                          }))
              .toList();
      for (var call : calls) assertAccepted(call.get(20, TimeUnit.SECONDS));
    }
    assertAccepted(post(fourth, target, Map.of("reason", "other")));
    assertThat(
            client
                .get()
                .uri("/api/people/{mark}", target)
                .retrieve()
                .toBodilessEntity()
                .getStatusCode()
                .value())
        .isEqualTo(404);
    assertThat(
            jdbc.queryForMap(
                "select total_count,pending_count,version,hidden_by from moderation_cases where kind='profile' and target=?",
                target))
        .containsEntry("total_count", 4L)
        .containsEntry("pending_count", 4L)
        .containsEntry("version", 4L)
        .containsEntry("hidden_by", "AUTO");
  }

  private CaseQuery.Summary current() {
    return cases.page(Queue.PENDING, Kind.PROFILE, null).items().stream()
        .filter(c -> c.target().equals(target))
        .findFirst()
        .orElseThrow();
  }

  private CaseQuery.Summary decide(CaseQuery.Summary item, Decision decision) {
    return transactions.execute(
        status -> {
          profiles.lock(target).orElseThrow();
          actions.lock(item.number()).orElseThrow();
          var result = actions.decide(item.number(), item.version(), decision);
          profiles.setHidden(target, result.hiddenBy() != HiddenBy.NONE);
          return result;
        });
  }

  @Test
  void restoreClosesOnlyTheCurrentRoundAndPreservesTheOriginalVotes() throws Exception {
    for (String credential :
        List.of(
            token,
            register("two").get("token").asString(),
            register("three").get("token").asString())) {
      assertAccepted(post(credential, target, Map.of("reason", "spam")));
    }
    var before = current();
    assertThat(before.hiddenBy()).isEqualTo(HiddenBy.NONE);
    var fourth = register("four").get("token").asString();
    assertAccepted(
        contracts
            .capture(
                "moderation-report-fourth", () -> post(fourth, target, Map.of("reason", "other")))
            .value());
    var auto = current();
    assertThat(auto.hiddenBy()).isEqualTo(HiddenBy.AUTO);
    assertThat(auto.reasons())
        .containsExactlyInAnyOrder(
            new CaseQuery.Reason("spam", 3), new CaseQuery.Reason("other", 1));
    assertThatThrownBy(() -> decide(before, Decision.DISMISS))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.status().value()).isEqualTo(409));
    assertThatThrownBy(() -> decide(auto, Decision.DISMISS)).isInstanceOf(ApiException.class);
    var restored = decide(auto, Decision.RESTORE);
    assertThat(restored.total()).isEqualTo(4);
    assertThat(restored.pending()).isZero();
    assertThat(restored.round()).isEqualTo(2);
    assertThat(restored.firstAt()).isNull();
    assertThat(profiles.inspect(target).orElseThrow().moderationHidden()).isFalse();
    assertAccepted(post(token, target, Map.of("reason", "abuse")));
    assertThat(cases.detail(auto.number()).orElseThrow().version()).isEqualTo(restored.version());
    assertAccepted(
        post(
            register("five").get("token").asString(),
            target,
            Map.of("reason", "personal", "note", "memo")));
    var next = current();
    assertThat(next.total()).isEqualTo(5);
    assertThat(next.pending()).isOne();
    assertThat(next.hiddenBy()).isEqualTo(HiddenBy.NONE);
    assertThat(next.reasons()).containsExactly(new CaseQuery.Reason("personal", 1));
    assertThat(cases.history(auto.number(), 1, 0).reports()).hasSize(4);
    assertThat(cases.history(auto.number(), 1, 0).decision().decision())
        .isEqualTo(Decision.RESTORE);
    assertThat(cases.history(auto.number(), 2, 0).reports())
        .extracting(CaseQuery.Entry::note)
        .containsExactly("memo");
  }

  @Test
  void staleLookupCannotDismissAReportCommittedBeforeLock() throws Exception {
    assertAccepted(post(token, target, Map.of("reason", "spam")));
    var item = current();
    String second = register("second").get("token").asString();
    assertThatThrownBy(
            () ->
                transactions.executeWithoutResult(
                    status -> {
                      cases.detail(item.number()).orElseThrow();
                      assertAccepted(post(second, target, Map.of("reason", "other")));
                      decide(item, Decision.DISMISS);
                    }))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.status().value()).isEqualTo(409));
    assertThat(current().pending()).isEqualTo(2);
  }

  @Test
  void confirmsAnAutomaticHideWithoutDowngradingItOnFurtherReports() throws Exception {
    for (String nickname : List.of("one", "two", "three", "four")) {
      assertAccepted(
          post(register(nickname).get("token").asString(), target, Map.of("reason", "spam")));
    }
    var manual = decide(current(), Decision.HIDE);
    assertThat(manual.hiddenBy()).isEqualTo(HiddenBy.MANUAL);
    assertThat(manual.pending()).isZero();
    assertThat(cases.history(manual.number(), 1, 0).decision().previousHiddenBy())
        .isEqualTo(HiddenBy.AUTO);
    for (String nickname : List.of("five", "six", "seven", "eight")) {
      assertAccepted(
          post(register(nickname).get("token").asString(), target, Map.of("reason", "spam")));
    }
    assertThat(current().hiddenBy()).isEqualTo(HiddenBy.MANUAL);
    assertThat(current().pending()).isEqualTo(4);
    var confirmed = decide(current(), Decision.HIDE);
    assertThat(confirmed.pending()).isZero();
    assertThat(confirmed.hiddenBy()).isEqualTo(HiddenBy.MANUAL);
    assertThatThrownBy(() -> decide(confirmed, Decision.HIDE)).isInstanceOf(ApiException.class);
  }

  @Test
  void onlyOpenRoundsCanBeDismissedAndManualHidesCanBeRestored() throws Exception {
    assertAccepted(post(token, target, Map.of("reason", "spam")));
    var open = current();
    assertThatThrownBy(() -> actions.lock(open.number()))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(() -> actions.decide(open.number(), open.version(), Decision.HIDE))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(() -> decide(open, Decision.RESTORE)).isInstanceOf(ApiException.class);
    var closed = decide(open, Decision.DISMISS);
    assertThatThrownBy(() -> decide(closed, Decision.DISMISS)).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> decide(closed, Decision.HIDE)).isInstanceOf(ApiException.class);
    assertAccepted(post(register("two").get("token").asString(), target, Map.of("reason", "spam")));
    var hidden = decide(current(), Decision.HIDE);
    assertThat(hidden.hiddenBy()).isEqualTo(HiddenBy.MANUAL);
    assertThat(profiles.inspect(target).orElseThrow().moderationHidden()).isTrue();
    assertThat(cases.page(Queue.HIDDEN, Kind.PROFILE, null).items())
        .extracting(CaseQuery.Summary::number)
        .contains(open.number());
    assertThatThrownBy(() -> decide(hidden, Decision.DISMISS)).isInstanceOf(ApiException.class);
    assertThat(decide(hidden, Decision.RESTORE).round()).isEqualTo(4);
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
                  mark.endsWith(" ")
                      ? "moderation-report-invalid-mark"
                      : "moderation-report-invalid-target",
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
