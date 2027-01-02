package com.haroya.road.flag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.flag.api.FlagReview;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.storage.api.PhotoObjects;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.RequestOutput;
import com.haroya.road.support.TestS3;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class FlagAccessTest {
  @Autowired TestS3 s3;
  @Autowired PhotoObjects objects;
  @Autowired JdbcTemplate jdbc;
  @Autowired FlagRepository flags;
  @MockitoSpyBean FlagReview review;
  @Autowired TransactionTemplate transactions;
  @Autowired QueryContracts contracts;
  @MockitoSpyBean ReportIntake reports;
  @MockitoSpyBean FlagAccess access;
  private DeviceFixture devices;
  private RestClient client;
  private User author;
  private User reader;
  private long flag;
  private byte[] jpeg;

  private record User(UUID id, String mark, String token) {}

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    devices = new DeviceFixture(jdbc);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
            .build();
    author = register("writer");
    reader = register("reader");
    var output = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "jpeg", output);
    jpeg = output.toByteArray();
    flag = plant(jpeg);
  }

  @Test
  void readOutageReturnsServiceUnavailableAndLogsOneWarning() throws Exception {
    s3.failNext(GetObjectRequest.class);
    try (var output = new RequestOutput()) {
      var response = photo(author, flag);
      assertThat(response.getStatusCode().value()).isEqualTo(503);
      assertThat(new String(response.getBody(), StandardCharsets.UTF_8))
          .isEqualTo("{\"error\":\"photo_storage_unavailable\"}");
      var event = output.find(response.getHeaders().get("X-Request-Id"), 503);
      assertThat(event.get("error_code").asString()).isEqualTo("photo_storage_unavailable");
      assertThat(event.get("level").asString()).isEqualTo("WARN");
      assertThat(event.has("fault")).isFalse();
    }
    image(photo(author, flag));
  }

  private User register(String name) throws Exception {
    var issued = DeviceFixture.issue(jdbc, name);
    String token = issued.get("token").asString();
    var hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
    devices.track(hash);
    return new User(devices.idFor(hash), issued.get("mark").asString(), token);
  }

  private int plantedDays;

  private long plant(byte[] photo) {
    var planted =
        new PeopleFlag(
            author.id(),
            UUID.randomUUID(),
            "s005093",
            "title",
            "body",
            photo,
            Instant.EPOCH.minusSeconds(86400L * plantedDays++));
    flags.insert(planted, photo);
    return planted.id();
  }

  private void receive(User user, Long openedDay) {
    jdbc.update(
        """
      insert into flag_receipts(viewer,flag,day,slot,received_at,expires_day,opened_day)
      values(uuid_to_bin(?),?,1,'N1',86400000,8,?)
      """,
        user.id().toString(),
        flag,
        openedDay);
  }

  @AfterEach
  void cleanup() {
    jdbc.update("delete from moderation_cases where kind='flag' and target=?", Long.toString(flag));
    jdbc.update("delete from reports where kind='flag' and target=?", Long.toString(flag));
    jdbc.update("delete from flag_receipts where flag=?", flag);
    jdbc.update(
        "delete from flag_photos where flag in (select id from people_flags where author=uuid_to_bin(?))",
        author.id().toString());
    jdbc.update("delete from people_flags where author=uuid_to_bin(?)", author.id().toString());
    devices.close();
  }

  @Test
  void bothRoutesRequireAuthentication() throws Exception {
    var anonymous = new User(null, null, null);
    var unknown = new User(null, null, UUID.randomUUID().toString());
    unauthorized(contracts.capture("flag-access-anonymous", () -> photo(anonymous, flag)).value());
    unauthorized(
        contracts.capture("flag-access-anonymous", () -> hide(anonymous, false, "")).value());
    unauthorized(contracts.capture("flag-access-unknown", () -> photo(unknown, flag)).value());
    unauthorized(contracts.capture("flag-access-unknown", () -> hide(unknown, true, "")).value());
  }

  private static void unauthorized(ResponseEntity<?> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(401);
  }

  @Test
  void returnsNotebookPhotoWithoutOpeningOrReceipt() throws Exception {
    receive(reader, 2L);
    image(contracts.capture("flag-photo", () -> photo(author, flag)).value());
    image(contracts.capture("flag-photo", () -> photo(reader, flag)).value());
    var stranger = register("other");
    image(contracts.capture("flag-photo", () -> photo(stranger, flag)).value());
    int before = s3.reads();
    missing(photo(reader, Long.MAX_VALUE));
    long withoutPhoto = plant(null);
    missing(contracts.capture("flag-photo", () -> photo(author, withoutPhoto)).value());
    assertThat(s3.reads()).isEqualTo(before);
  }

  @Test
  void originalPhotoUrlClosesForEveryoneAndRestoreKeepsPersonalHides() throws Exception {
    var other = register("other");
    receive(reader, 2L);
    receive(other, 2L);
    image(photo(author, flag));
    image(photo(reader, flag));
    noContent(hide(reader, false, ""));
    image(photo(other, flag));
    setHidden(true);
    int reads = s3.reads();
    for (var user : List.of(author, reader, other)) {
      missing(contracts.capture("flag-photo", () -> photo(user, flag)).value());
    }
    assertThat(s3.reads()).isEqualTo(reads);
    setHidden(false);
    image(photo(author, flag));
    image(photo(other, flag));
    int afterRestore = s3.reads();
    missing(photo(reader, flag));
    assertThat(s3.reads()).isEqualTo(afterRestore);
    assertThat(notes()).isEmpty();
  }

  @Test
  void missingOriginalStopsAReportBeforeIntake() throws Exception {
    var response =
        contracts
            .capture(
                "flag-report-missing",
                () -> send(reader, Long.MAX_VALUE, Map.of("report", true, "note", "")))
            .value();
    assertThat(response.getStatusCode().value()).isEqualTo(404);
    assertThat(notes()).isEmpty();
  }

  @Test
  void reviewRequiresTheCallersTransactionAndHandlesMissingOriginals() {
    assertThatThrownBy(() -> review.inspect(flag))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(() -> review.lock(flag))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(() -> review.setHidden(flag, true))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(() -> review.photo(flag))
        .isInstanceOf(IllegalTransactionStateException.class);
    transactions.executeWithoutResult(
        status -> {
          assertThat(review.inspect(Long.MAX_VALUE)).isEmpty();
          assertThat(review.lock(Long.MAX_VALUE)).isEmpty();
          assertThat(review.photo(Long.MAX_VALUE)).isEmpty();
        });
    assertThatThrownBy(
            () ->
                transactions.executeWithoutResult(
                    status -> review.setHidden(Long.MAX_VALUE, false)))
        .isInstanceOf(ApiException.class);
  }

  @Test
  void reviewingATitleCannotBorrowAnotherOpeningOrALaterOne() throws Exception {
    receive(reader, null);
    var other = register("other");
    receive(other, 2L);
    noContent(hide(other, false, ""));
    noContent(hide(reader, true, ""));
    jdbc.update(
        "update flag_receipts set opened_day=3 where viewer=uuid_to_bin(?) and flag=?",
        reader.id().toString(),
        flag);
    noContent(hide(reader, true, "again"));
    transactions.executeWithoutResult(
        status -> {
          var detail = review.inspect(flag).orElseThrow();
          assertThat(detail.title()).isEqualTo("title");
          assertThat(detail.body()).isNull();
          assertThat(detail.hasPhoto()).isFalse();
          assertThat(review.photo(flag)).isEmpty();
        });
  }

  @Test
  void anOpenedReportAfterPersonalHideAllowsReviewOfOnlyThatFlag() {
    receive(reader, 2L);
    noContent(hide(reader, false, ""));
    noContent(hide(reader, true, "note"));
    long another = plant(jpeg);
    transactions.executeWithoutResult(
        status -> {
          assertThat(review.lock(flag)).contains(false);
          review.setHidden(flag, true);
          var detail = review.inspect(flag).orElseThrow();
          assertThat(detail.hidden()).isTrue();
          assertThat(detail.body()).isEqualTo("body");
          assertThat(detail.hasPhoto()).isTrue();
          assertThat(review.photo(flag)).contains(jpeg);
          assertThat(review.inspect(another).orElseThrow().body()).isNull();
          assertThat(review.photo(another)).isEmpty();
          status.setRollbackOnly();
        });
    image(photo(author, flag));
    jdbc.update("update flag_receipts set opened_day=null where flag=?", flag);
    transactions.executeWithoutResult(
        status -> {
          assertThat(review.inspect(flag).orElseThrow().body()).isNull();
          assertThat(review.photo(flag)).isEmpty();
        });
  }

  private void setHidden(boolean hidden) {
    transactions.executeWithoutResult(
        status -> {
          assertThat(review.lock(flag)).contains(!hidden);
          review.setHidden(flag, hidden);
        });
  }

  @Test
  void photoDoesNotOpenReceiptAndHidingRemovesNotebookAccess() throws Exception {
    receive(reader, null);
    receive(register("other"), 2L);
    image(contracts.capture("flag-photo", () -> photo(reader, flag)).value());
    noContent(contracts.capture("flag-hide", () -> hide(reader, false, "ignored")).value());
    noContent(contracts.capture("flag-hide-repeat", () -> hide(reader, false, "")).value());
    assertThat(hidden()).isTrue();
    visible(reader, false);
    assertThat(notes()).isEmpty();
  }

  @Test
  void rechecksBlocksOnEachRequest() throws Exception {
    receive(reader, 2L);
    image(photo(reader, flag));
    var path = "/api/people/{mark}/block";
    try {
      noContent(
          client
              .put()
              .uri(path, author.mark())
              .headers(h -> h.setBearerAuth(reader.token()))
              .retrieve()
              .toBodilessEntity());
      int reads = s3.reads();
      missing(contracts.capture("flag-photo-blocked", () -> photo(reader, flag)).value());
      assertThat(s3.reads()).isEqualTo(reads);
      image(photo(author, flag));
    } finally {
      noContent(
          client
              .delete()
              .uri(path, author.mark())
              .headers(h -> h.setBearerAuth(reader.token()))
              .retrieve()
              .toBodilessEntity());
    }
    image(photo(reader, flag));
  }

  @Test
  void authorsCannotReportTheirOwnFlag() throws Exception {
    receive(register("other"), 2L);
    var denied = contracts.capture("flag-hide-missing", () -> hide(author, true, "")).value();
    assertThat(denied.getStatusCode().value()).isEqualTo(404);
    assertThat(denied.getBody().path("error").asString()).isEqualTo("not_found");
    assertThat(
            jdbc.queryForObject(
                "select hidden from flag_receipts where flag=?", Boolean.class, flag))
        .isFalse();
    assertThat(notes()).isEmpty();
  }

  @Test
  void reportPreservesOpeningAndFirstNoteAndHidesOnlyThisReceipt() throws Exception {
    var other = register("other");
    receive(reader, 2L);
    receive(other, 2L);
    String note = "👩‍👩‍👧‍👧".repeat(500);
    noContent(
        contracts.capture("flag-hide-report", () -> hide(reader, true, " " + note + " ")).value());
    noContent(
        contracts.capture("flag-hide-report-repeat", () -> hide(reader, true, "changed")).value());
    assertThat(notes()).containsExactly(note);
    assertThat(hidden()).isTrue();
    assertThat(
            jdbc.queryForObject(
                "select opened_day from flag_receipts where viewer=uuid_to_bin(?) and flag=?",
                Long.class,
                reader.id().toString(),
                flag))
        .isEqualTo(2L);
    missing(contracts.capture("flag-photo", () -> photo(reader, flag)).value());
    image(photo(other, flag));
    image(photo(author, flag));
  }

  @Test
  void malformedRequestsAndOverlongReportsDoNotHide() {
    receive(reader, 2L);
    for (var body :
        List.of(
            Map.of(),
            Map.of("report", "false", "note", ""),
            Map.of("report", true, "note", 1),
            Map.of("report", false))) {
      assertThat(send(reader, flag, body).getStatusCode().value()).isEqualTo(400);
    }
    var rejected = hide(reader, true, "a".repeat(501));
    assertThat(rejected.getStatusCode().value()).isEqualTo(400);
    assertThat(rejected.getBody().path("error").asString()).isEqualTo("report_note");
    assertThat(hidden()).isFalse();
    assertThat(notes()).isEmpty();
    image(photo(reader, flag));
  }

  @Test
  void fourthReceiptReportHidesThePhotoForOtherReaders() throws Exception {
    receive(reader, 2L);
    for (var member : List.of(register("one"), register("two"), register("three"))) {
      receive(member, 2L);
      noContent(hide(member, true, "note"));
    }
    image(photo(reader, flag));
    var last = register("four");
    receive(last, 2L);
    noContent(contracts.capture("flag-hide-fourth", () -> hide(last, true, "note")).value());
    missing(photo(reader, flag));
    assertThat(hidden()).isFalse();
  }

  @Test
  void failedSourceWriteRollsBackCaseReportAndReceipt() throws Exception {
    receive(reader, 2L);
    for (var member : List.of(register("one"), register("two"), register("three"))) {
      receive(member, 2L);
      noContent(hide(member, true, "note"));
    }
    doAnswer(
            call -> {
              call.callRealMethod();
              throw ApiException.conflict("source");
            })
        .when(AopTestUtils.<FlagReview>getUltimateTargetObject(review))
        .setHidden(flag, true);
    assertThat(hide(reader, true, "note").getStatusCode().value()).isEqualTo(409);
    assertThat(hidden()).isFalse();
    assertThat(notes()).isEmpty();
    image(photo(reader, flag));
    assertThat(
            jdbc.queryForMap(
                "select pending_count,version,hidden_by from moderation_cases where kind='flag' and target=?",
                Long.toString(flag)))
        .containsEntry("pending_count", 3L)
        .containsEntry("version", 3L)
        .containsEntry("hidden_by", "NONE");
  }

  @Test
  void failureAfterReportInsertRollsBackBothWrites() throws Exception {
    receive(reader, 2L);
    doAnswer(
            call -> {
              call.callRealMethod();
              throw ApiException.conflict("report");
            })
        .doCallRealMethod()
        .when(AopTestUtils.<ReportIntake>getUltimateTargetObject(reports))
        .accept(reader.id(), ReportIntake.Kind.FLAG, Long.toString(flag), null, "note");
    var failed = contracts.capture("flag-hide-report", () -> hide(reader, true, "note")).value();
    assertThat(failed.getStatusCode().value()).isEqualTo(409);
    assertThat(hidden()).isFalse();
    assertThat(notes()).isEmpty();
    image(photo(reader, flag));
    transactions.executeWithoutResult(status -> assertThat(review.photo(flag)).isEmpty());
    noContent(hide(reader, true, "note"));
    assertThat(notes()).containsExactly("note");
  }

  @Test
  void reportHoldsBothLocksThroughIntakeEvenDuringGlobalHide() {
    receive(reader, 2L);
    setHidden(true);
    doAnswer(
            call -> {
              try (var other = Executors.newSingleThreadExecutor()) {
                other
                    .submit(
                        () -> {
                          assertThat(
                                  jdbc.queryForList(
                                      "select id from people_flags where id=? for update skip locked",
                                      flag))
                              .isEmpty();
                          assertThat(
                                  jdbc.queryForList(
                                      "select flag from flag_receipts where viewer=uuid_to_bin(?) and flag=? for update skip locked",
                                      reader.id().toString(),
                                      flag))
                              .isEmpty();
                        })
                    .get(10, TimeUnit.SECONDS);
              }
              return call.callRealMethod();
            })
        .when(AopTestUtils.<ReportIntake>getUltimateTargetObject(reports))
        .accept(reader.id(), ReportIntake.Kind.FLAG, Long.toString(flag), null, "note");
    noContent(hide(reader, true, "note"));
    assertThat(notes()).containsExactly("note");
    missing(photo(author, flag));
    setHidden(false);
    missing(photo(reader, flag));
    image(photo(author, flag));
  }

  @Test
  void concurrentReportsCommitOnce() throws Exception {
    receive(reader, null);
    var start = new CyclicBarrier(2);
    doAnswer(
            call -> {
              start.await(10, TimeUnit.SECONDS);
              return call.callRealMethod();
            })
        .when(AopTestUtils.<FlagAccess>getUltimateTargetObject(access))
        .hide(new Viewer(reader.id(), reader.mark()), flag, true, "first");
    Callable<ResponseEntity<JsonNode>> request = () -> hide(reader, true, "first");
    try (var workers = Executors.newFixedThreadPool(2)) {
      var first = workers.submit(request);
      var second = workers.submit(request);
      noContent(first.get(20, TimeUnit.SECONDS));
      noContent(second.get(20, TimeUnit.SECONDS));
    }
    assertThat(hidden()).isTrue();
    assertThat(notes()).containsExactly("first");
  }

  @Test
  void onlyTheAuthorDeletesTheirFlagAndItLeavesEveryShelf() throws Exception {
    receive(reader, 2L);
    long other = plant(jpeg);
    String key = photoKey();
    assertThat(delete(new User(null, null, null), flag).getStatusCode().value()).isEqualTo(401);
    var denied = contracts.capture("flag-delete-missing", () -> delete(reader, flag)).value();
    assertThat(denied.getStatusCode().value()).isEqualTo(404);
    assertThat(denied.getBody().path("error").asString()).isEqualTo("not_found");
    image(photo(reader, flag));
    noContent(contracts.capture("flag-delete", () -> delete(author, flag)).value());
    missing(photo(author, flag));
    missing(photo(reader, flag));
    assertThat(objects.list(key)).isEmpty();
    assertThat(rows("people_flags", "id") + rows("flag_receipts", "flag")).isZero();
    assertThat(rows("flag_photos", "flag")).isZero();
    assertThat(delete(author, flag).getStatusCode().value()).isEqualTo(404);
    image(photo(author, other));
  }

  @Test
  void deletingAReportedFlagKeepsWhatWasReported() throws Exception {
    receive(reader, 2L);
    noContent(hide(reader, true, "note"));
    String key = photoKey();
    noContent(contracts.capture("flag-delete-reported", () -> delete(author, flag)).value());
    assertThat(
            jdbc.queryForMap(
                "select body,object_key from case_evidence join moderation_cases using(case_number) where kind='flag' and target=?",
                Long.toString(flag)))
        .containsEntry("body", "title\nbody")
        .containsEntry("object_key", key);
    assertThat(objects.get(key)).hasValue(jpeg);
    jdbc.update(
        "delete e from case_evidence e join moderation_cases c using(case_number) where c.kind='flag' and c.target=?",
        Long.toString(flag));
    objects.delete(key);
  }

  @Test
  void onlyTheAuthorChangesThePhotoAndNothingElse() throws Exception {
    var before = card(author);
    String old = photoKey();
    byte[] next = jpeg(8);
    assertThat(change(new User(null, null, null), flag, next).getStatusCode().value())
        .isEqualTo(401);
    var denied =
        contracts.capture("flag-photo-change-missing", () -> change(reader, flag, next)).value();
    assertThat(denied.getStatusCode().value()).isEqualTo(404);
    assertThat(denied.getBody().path("error").asString()).isEqualTo("not_found");
    image(photo(reader, flag));

    var changed = contracts.capture("flag-photo-change", () -> change(author, flag, next)).value();
    assertThat(changed.getStatusCode().value()).isEqualTo(200);
    assertThat(changed.getBody().path("content").path("hasPhoto").asBoolean()).isTrue();
    assertThat(width(photo(reader, flag))).isEqualTo(8);
    assertThat(card(author)).isEqualTo(before);
    assertThat(objects.list(old)).isEmpty();
    String current = photoKey();
    assertThat(
            contracts
                .capture("flag-photo-change-same", () -> change(author, flag, next))
                .value()
                .getStatusCode()
                .value())
        .isEqualTo(200);
    assertThat(photoKey()).isEqualTo(current);

    var removed = contracts.capture("flag-photo-remove", () -> change(author, flag, null)).value();
    assertThat(removed.getBody().path("content").path("hasPhoto").asBoolean()).isFalse();
    missing(photo(author, flag));
    assertThat(objects.list(current)).isEmpty();
    assertThat(rows("flag_photos", "flag")).isZero();

    var added = contracts.capture("flag-photo-add", () -> change(author, flag, next)).value();
    assertThat(added.getBody().path("content").path("hasPhoto").asBoolean()).isTrue();
    assertThat(width(photo(reader, flag))).isEqualTo(8);
  }

  @Test
  void aReportedOrHiddenFlagKeepsThePhotoThatWasSeen() throws Exception {
    noContent(hide(reader, true, "note"));
    String key = photoKey();
    for (byte[] next : Arrays.asList(jpeg(8), null)) {
      var refused = change(author, flag, next);
      assertThat(refused.getStatusCode().value()).isEqualTo(409);
      assertThat(refused.getBody().path("error").asString()).isEqualTo("photo_locked");
    }
    assertThat(photoKey()).isEqualTo(key);
    image(photo(author, flag));
    setHidden(true);
    assertThat(change(author, flag, jpeg(8)).getStatusCode().value()).isEqualTo(404);
    assertThat(photoKey()).isEqualTo(key);
  }

  @Test
  void anUnreadablePhotoLeavesTheOldOne() throws Exception {
    var broken = new HashMap<String, Object>();
    assertThat(put(author, flag, broken).getBody().path("error").asString())
        .isEqualTo("body_unreadable");
    broken.put("photo", "bm90IGEgcGhvdG8=");
    assertThat(put(author, flag, broken).getBody().path("error").asString()).isEqualTo("photo");
    image(photo(author, flag));
    s3.failNext(PutObjectRequest.class);
    assertThat(change(author, flag, jpeg(8)).getStatusCode().value()).isEqualTo(503);
    image(photo(author, flag));
  }

  private static byte[] jpeg(int side) throws Exception {
    var output = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB), "jpeg", output);
    return output.toByteArray();
  }

  private static int width(ResponseEntity<byte[]> response) throws Exception {
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    return ImageIO.read(new ByteArrayInputStream(response.getBody())).getWidth();
  }

  private JsonNode card(User user) {
    return client
        .get()
        .uri("/api/stations/s005093/notebook")
        .headers(h -> h.setBearerAuth(user.token()))
        .retrieve()
        .body(JsonNode.class);
  }

  private ResponseEntity<JsonNode> change(User user, long id, byte[] jpeg) {
    var body = new HashMap<String, Object>();
    body.put("photo", jpeg);
    return put(user, id, body);
  }

  private ResponseEntity<JsonNode> put(User user, long id, Map<String, Object> body) {
    var request = client.put().uri("/api/flags/{id}/photo", id);
    if (user.token() != null) request.headers(h -> h.setBearerAuth(user.token()));
    return request.body(body).retrieve().toEntity(JsonNode.class);
  }

  @Test
  void aHiddenFlagStaysForReview() throws Exception {
    setHidden(true);
    assertThat(delete(author, flag).getStatusCode().value()).isEqualTo(404);
    assertThat(rows("people_flags", "id")).isEqualTo(1);
  }

  private String photoKey() {
    return jdbc.queryForObject(
        "select object_key from flag_photos where flag=?", String.class, flag);
  }

  private int rows(String table, String column) {
    return jdbc.queryForObject(
        "select count(*) from " + table + " where " + column + "=?", Integer.class, flag);
  }

  private ResponseEntity<JsonNode> delete(User user, long id) {
    var request = client.delete().uri("/api/flags/{id}", id);
    if (user.token() != null) request.headers(h -> h.setBearerAuth(user.token()));
    return request.retrieve().toEntity(JsonNode.class);
  }

  private boolean hidden() {
    return jdbc.queryForObject(
        "select hidden from flag_receipts where viewer=uuid_to_bin(?) and flag=?",
        Boolean.class,
        reader.id().toString(),
        flag);
  }

  private List<String> notes() {
    return jdbc.queryForList(
        "select note from reports where reporter=uuid_to_bin(?) and kind='flag' and target=? and reason is null",
        String.class,
        reader.id().toString(),
        Long.toString(flag));
  }

  private ResponseEntity<byte[]> photo(User user, long id) {
    var request = client.get().uri("/api/flags/{id}/photo", id);
    if (user.token() != null) request.headers(h -> h.setBearerAuth(user.token()));
    return request.retrieve().toEntity(byte[].class);
  }

  private ResponseEntity<JsonNode> hide(User user, boolean report, String note) {
    return send(user, flag, Map.of("report", report, "note", note));
  }

  private ResponseEntity<JsonNode> send(User user, long id, Object body) {
    var request = client.post().uri("/api/flags/{id}/hide", id);
    if (user.token() != null) request.headers(h -> h.setBearerAuth(user.token()));
    return request.body(body).retrieve().toEntity(JsonNode.class);
  }

  private void image(ResponseEntity<byte[]> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(200);
    assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_JPEG);
    assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
    assertThat(response.getBody()).isEqualTo(jpeg);
  }

  private static void missing(ResponseEntity<byte[]> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(404);
    assertThat(new String(response.getBody(), StandardCharsets.UTF_8))
        .isEqualTo("{\"error\":\"not_found\"}");
  }

  private static void noContent(ResponseEntity<?> response) {
    assertThat(response.getStatusCode().value()).isEqualTo(204);
    assertThat(response.getBody()).isNull();
  }

  @Test
  void notebookHidesWithoutReceiptsAndArchiveKeepsReportedContent() throws Exception {
    noContent(delete(author, flag));
    var response =
        client
            .post()
            .uri("/api/flags/notebook")
            .headers(h -> h.setBearerAuth(author.token))
            .body(
                Map.of(
                    "requestId",
                    UUID.randomUUID(),
                    "station",
                    "s005093",
                    "title",
                    "title",
                    "body",
                    "body",
                    "photo",
                    jpeg))
            .retrieve()
            .toEntity(JsonNode.class);
    assertThat(response.getStatusCode().value()).isEqualTo(201);
    flag = response.getBody().path("id").asLong();
    visible(reader, true);
    assertThat(hide(reader, true, "a".repeat(501)).getStatusCode().value()).isEqualTo(400);
    visible(reader, true);
    noContent(hide(reader, false, ""));
    noContent(hide(reader, false, ""));
    visible(reader, false);
    noContent(hide(reader, true, "note"));
    noContent(hide(reader, true, "again"));
    assertThat(notes()).containsExactly("note");
    assertThat(rows("flag_receipts", "flag")).isZero();
    visible(author, true);
    String key = photoKey();
    noContent(delete(author, flag));
    assertThat(
            jdbc.queryForMap(
                "select body,object_key from case_evidence join moderation_cases using(case_number) where kind='flag' and target=?",
                Long.toString(flag)))
        .containsEntry("body", "title\nbody")
        .containsEntry("object_key", key);
    assertThat(objects.get(key)).isPresent();
    objects.delete(key);
  }

  private void visible(User user, boolean allowed) {
    var station =
        client
            .get()
            .uri("/api/stations/s005093/notebook")
            .headers(h -> h.setBearerAuth(user.token))
            .retrieve()
            .body(JsonNode.class);
    assertThat(station.path("total").asInt()).isEqualTo(allowed ? 1 : 0);
    assertThat(station.path("cards").size()).isEqualTo(allowed ? 1 : 0);
    var list =
        client
            .get()
            .uri("/api/notebooks")
            .headers(h -> h.setBearerAuth(user.token))
            .retrieve()
            .body(JsonNode.class);
    assertThat(list.size()).isEqualTo(allowed ? 1 : 0);
    if (allowed) image(photo(user, flag));
    else missing(photo(user, flag));
  }

  @Test
  void bothBlockDirectionsAndGlobalReportsApplyToAllNotebookReads() throws Exception {
    for (var actor : List.of(reader, author)) {
      var mark = actor == reader ? author.mark : reader.mark;
      var path = "/api/people/{mark}/block";
      noContent(
          client
              .put()
              .uri(path, mark)
              .headers(h -> h.setBearerAuth(actor.token))
              .retrieve()
              .toBodilessEntity());
      try {
        visible(reader, false);
        assertThat(hide(reader, true, "").getStatusCode().value()).isEqualTo(404);
      } finally {
        noContent(
            client
                .delete()
                .uri(path, mark)
                .headers(h -> h.setBearerAuth(actor.token))
                .retrieve()
                .toBodilessEntity());
      }
      visible(reader, true);
    }
    for (int i = 0; i < 4; i++) noContent(hide(register("report" + i), true, ""));
    visible(reader, false);
    visible(author, false);
  }
}
