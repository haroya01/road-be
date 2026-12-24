package com.haroya.road.admin;

import static com.haroya.road.admin.VirtualPasskey.*;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.device.api.Suspensions;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.moderation.fixture.ReportFixture;
import com.haroya.road.support.IntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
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
class PeopleTest extends AdminWebTest {
  @Autowired Suspensions suspensions;
  @Autowired ReportIntake reports;
  @Autowired TransactionTemplate tx;
  @Autowired com.haroya.road.storage.api.PhotoObjects objects;
  final List<UUID> people = new ArrayList<>();
  VirtualPasskey passkey;
  Browser browser;

  @BeforeEach
  void setup() throws Exception {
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
    browser = login();
  }

  Browser login() throws Exception {
    var next = new Browser(false);
    next.exchange(
        "/admin/auth/verify", passkey.answer(next.options("/admin/auth"), PUBLIC, true), 204);
    next.page();
    return next;
  }

  @AfterEach
  void cleanup() {
    for (var id : people) {
      jdbc.update("delete from apple_bans where subject_hash=unhex(sha2(?,256))", id.toString());
      ReportFixture.cleanup(jdbc, id);
      jdbc.update("delete from notes where device_id=uuid_to_bin(?)", id.toString());
      jdbc.update("delete from apple_identities where device=uuid_to_bin(?)", id.toString());
      jdbc.update("delete from devices where id=uuid_to_bin(?)", id.toString());
    }
  }

  record Person(UUID id, String bearer, String mark) {}

  Person person(String nickname) {
    var id = UUID.randomUUID();
    people.add(id);
    String bearer = UUID.randomUUID().toString();
    String mark = id.toString().replace("-", "").substring(0, 16);
    jdbc.update(
        "insert into devices(id,token_hash,nickname,nickname_key,mark,created_at) values(uuid_to_bin(?),unhex(sha2(?,256)),?,?,?,?)",
        id.toString(),
        bearer,
        nickname,
        nickname,
        mark,
        java.time.LocalDateTime.ofInstant(clock.instant(), java.time.ZoneOffset.UTC));
    jdbc.update(
        "insert into apple_identities(subject_hash,device,authorized_at) values(unhex(sha2(?,256)),uuid_to_bin(?),1)",
        id.toString(),
        id.toString());
    return new Person(id, bearer, mark);
  }

  long note(Person author) {
    jdbc.update(
        "insert into notes(device_id,station_id,category,body,created_at) values(uuid_to_bin(?),'s000001','chat','hello',?)",
        author.id().toString(),
        java.time.LocalDateTime.ofInstant(clock.instant(), java.time.ZoneOffset.UTC));
    return jdbc.queryForObject(
        "select max(id) from notes where device_id=uuid_to_bin(?)",
        Long.class,
        author.id().toString());
  }

  ResponseEntity<JsonNode> api(HttpMethod method, String path, String bearer, Object body) {
    var request =
        RestClient.builder()
            .defaultStatusHandler(HttpStatusCode::isError, (q, r) -> {})
            .build()
            .method(method)
            .uri("http://localhost:" + port + path)
            .contentType(MediaType.APPLICATION_JSON);
    if (body != null) request.body(body);
    if (bearer != null) request.headers(h -> h.setBearerAuth(bearer));
    return request.retrieve().toEntity(JsonNode.class);
  }

  int notes(String bearer) {
    return api(HttpMethod.GET, "/api/notes?stations=s000001", bearer, null)
        .getBody()
        .path("notes")
        .size();
  }

  void confirm(UUID id, String action, String reason) throws Exception {
    var target = new AdminSession.Target(id, 0L, action, reason);
    var options =
        JSON.readTree(
            browser.exchange("/admin/reauth/options", JSON.writeValueAsString(target), 200));
    browser.exchange("/admin/reauth/verify", passkey.answer(options, PUBLIC, true), 204);
  }

  @Test
  void suspensionStopsWritingHidesEverythingAndCanBeLifted() throws Exception {
    var author = person("author");
    var reader = person("reader");
    long note = note(author);
    assertThat(notes(null)).isOne();
    assertThat(notes(reader.bearer())).isOne();
    tx.executeWithoutResult(
        status -> reports.accept(reader.id(), Kind.NOTE, Long.toString(note), "abuse", null));
    String number =
        jdbc.queryForObject(
            "select bin_to_uuid(case_number) from moderation_cases where kind='note' and target=?",
            String.class,
            Long.toString(note));
    assertThat(browser.exchange("/admin/cases/" + number, null, 200)).contains("/author");
    browser.exchange("/admin/cases/" + number + "/author", null, 303);
    String page = "/admin/people/" + author.id();
    assertThat(browser.response.getHeaders().getFirst("Location")).isEqualTo(page);
    assertThat(browser.exchange(page, null, 200)).contains("author", "이용 중", "패스키 확인 후 정지");

    String form = "version=0&action=SUSPEND&reason=ABUSE";
    browser.exchange(page + "/suspend", form, 403);
    browser = login();
    confirm(author.id(), "SUSPEND", "SPAM");
    browser.exchange(page + "/suspend", form, 403);
    browser = login();
    confirm(author.id(), "SUSPEND", "ABUSE");
    browser.exchange(page + "/suspend", form, 303);
    assertThat(browser.exchange(page, null, 200)).contains("괴롭힘", "패스키 확인 후 풀기");
    confirm(author.id(), "SUSPEND", "ABUSE");
    browser.exchange(page + "/suspend", form, 409);

    assertThat(notes(null)).isZero();
    assertThat(notes(reader.bearer())).isZero();
    assertThat(notes(author.bearer())).isOne();
    assertThat(
            api(HttpMethod.GET, "/api/people/" + author.mark(), reader.bearer(), null)
                .getStatusCode()
                .value())
        .isEqualTo(404);
    var refused =
        api(HttpMethod.PATCH, "/api/devices/me", author.bearer(), Map.of("nickname", "renamed"));
    assertThat(refused.getStatusCode().value()).isEqualTo(403);
    assertThat(refused.getBody().path("error").asString()).isEqualTo("suspended");
    assertThat(api(HttpMethod.GET, "/api/me/blocks", author.bearer(), null).getStatusCode().value())
        .isEqualTo(200);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from apple_bans where subject_hash=unhex(sha2(?,256))",
                Integer.class,
                author.id().toString()))
        .isOne();

    confirm(author.id(), "LIFT", "REVIEWED");
    browser.exchange(page + "/lift", "version=0&action=LIFT&reason=REVIEWED", 303);
    assertThat(suspensions.all()).doesNotContain(author.id());
    assertThat(notes(null)).isOne();
    assertThat(jdbc.queryForObject("select count(*) from apple_bans", Integer.class)).isZero();
    assertThat(
            jdbc.queryForList(
                "select action from admin_audit where target_ref=? order by occurred_at,action",
                String.class,
                author.id().toString()))
        .containsOnlyOnce("SUSPEND", "LIFT");
  }

  @Test
  void deskShowsProblemsFirstAndTimetablesByStation() throws Exception {
    var rider = person("deskrider");
    assertThat(browser.exchange("/admin/people", null, 200)).contains(">deskrider</a>");
    assertThat(browser.exchange("/admin/stats", null, 200))
        .contains(
            "켜진 지",
            "24시간 서버 오류",
            "공공데이터",
            "확인 없이 옴",
            "지금은 확인되지 않은 요청에도 답합니다",
            "href=\"/admin/cases\"");
    assertThat(browser.exchange("/admin/timetables", null, 200)).contains("아직 모인 기록이 없습니다");
    jdbc.update(
        "insert into survey_rides values(uuid_to_bin(?),uuid_to_bin(?),'8bc738b932','2026-12-21','weekday','急行','rider')",
        rider.id().toString(),
        rider.id().toString());
    jdbc.update(
        "insert into survey_stops values(uuid_to_bin(?),uuid_to_bin(?),0,'s003565','s003667',null,1452,true),(uuid_to_bin(?),uuid_to_bin(?),1,'s003667',null,1455,null,true)",
        rider.id().toString(),
        rider.id().toString(),
        rider.id().toString(),
        rider.id().toString());
    jdbc.update(
        "insert into observed_times values('8bc738b932','s003565','weekday','s003667','2026-12-20',481,'','',1)");
    jdbc.update(
        "insert into observed_minutes values('8bc738b932','s003565','weekday','s003667','2026-12-01',481,'','',2),('0137a00000','s003565','weekday','s003667','2026-11-01',481,'','',2)");
    jdbc.update(
        "insert into observed_tallies values('8bc738b932','s003565','weekday','s003667','2026-12-01','days','',0,2)");
    try {
      assertThat(browser.exchange("/admin/timetables", null, 200))
          .contains("新宿線", "12.21", "<td>11월</td>")
          .doesNotContain("篠崎");
      assertThat(browser.exchange("/admin/timetables?line=8bc738b932", null, 200))
          .contains(">篠崎</a>", "조각 3 · 직접 1")
          .doesNotContain("瑞江");
      assertThat(browser.exchange("/admin/timetables?line=8bc738b932&station=s003565", null, 200))
          .contains("篠崎 → 瑞江", "평일", "아침 모으는 중 2/10일", "직접 탄 기록", "<b>12</b>", "急行")
          .containsPattern("<th>0</th>");
      assertThat(browser.exchange("/admin/timetables?line=unknown&station=x", null, 200))
          .contains("노선을 고르면");
      new Browser(false).exchange("/admin/timetables", null, 403);
    } finally {
      jdbc.update("delete from observed_times where seen>0");
      jdbc.update("delete from observed_minutes where days>0");
      jdbc.update("delete from observed_tallies where seen>0");
    }
  }

  private int surveyed() {
    return api(
            HttpMethod.GET, "/api/observed/timetables?line=8bc738b932&station=s003565", null, null)
        .getBody()
        .at("/surveyed/0/departures/0/minute")
        .asInt(0);
  }

  @Test
  void opensALineWithAPasskeyThenHidesFixesAndRestoresATime() throws Exception {
    var rider = person("opener");
    String id = rider.id().toString();
    jdbc.update(
        "insert into survey_rides values(uuid_to_bin(?),uuid_to_bin(?),'8bc738b932','2026-12-21','weekday','急行','rider')",
        id,
        id);
    jdbc.update(
        "insert into survey_stops values(uuid_to_bin(?),uuid_to_bin(?),0,'s003565','s003667',null,1439,true),(uuid_to_bin(?),uuid_to_bin(?),1,'s003667',null,1442,null,true)",
        id,
        id,
        id,
        id);
    var number = AdminTimetables.number("8bc738b932");
    String page = "/admin/timetables?line=8bc738b932&station=s003565";
    String place = "line=8bc738b932&station=s003565";
    String open = "version=0&action=OPEN&reason=TIMETABLE&" + place;
    String opening = "/admin/timetables/" + number + "/open";
    try {
      assertThat(browser.exchange(page, null, 200)).contains("비공개입니다", opening, "23:59");
      assertThat(surveyed()).isZero();
      browser.exchange(opening, open, 403);
      browser = login();
      confirm(number, "OPEN", "TIMETABLE");
      browser.exchange(opening, open, 303);
      assertThat(browser.response.getHeaders().getFirst("Location")).isEqualTo(page);
      assertThat(surveyed()).isEqualTo(1439);
      assertThat(browser.exchange(page, null, 200)).contains("공개 중", "공개 끄기");
      confirm(number, "OPEN", "TIMETABLE");
      browser.exchange(opening, open, 409);
      browser.exchange(opening, open.replace("8bc738b932", "0137a00000"), 400);

      String time =
          place + "&toward=s003667&day=weekday&minute=1439&grade=%E6%80%A5%E8%A1%8C&action=";
      String edit = "/admin/timetables/edit";
      browser.exchange(edit, time + "HIDE", 303);
      assertThat(surveyed()).isZero();
      assertThat(browser.exchange(page, null, 200)).contains("class=\"hidden\"", "되돌리기");
      browser.exchange(edit, time + "FIX&time=00:01", 303);
      assertThat(surveyed()).isEqualTo(1441);
      assertThat(browser.exchange(page, null, 200))
          .contains("class=\"edited\"", "잰 시각 23:59", "value=\"00:01\"");
      browser.exchange(edit, time + "UNDO", 303);
      assertThat(surveyed()).isEqualTo(1439);
      browser.exchange(edit, time + "UNDO", 409);
      browser.exchange(edit, time + "FIX", 400);
      browser.exchange(edit, time + "FIX&time=23:40", 400);
      browser.exchange(edit, time + "ADD", 400);
      browser.exchange(edit, time.replace("1439", "1300") + "HIDE", 409);

      browser.exchange("/admin/timetables/close", place, 303);
      assertThat(surveyed()).isZero();
      browser.exchange("/admin/timetables/close", "line=8bc738b932&station=", 409);
      assertThat(
              jdbc.queryForList(
                  "select action from admin_audit where target_ref like '%8bc738b932%' and reason='TIMETABLE'",
                  String.class))
          .containsExactlyInAnyOrder("OPEN", "HIDE", "FIX", "UNDO", "CLOSE");
      new Browser(false).exchange(edit, time + "HIDE", 403);
    } finally {
      jdbc.update("delete from open_lines where line='8bc738b932'");
      jdbc.update("delete from survey_edits where line='8bc738b932'");
    }
  }

  @Test
  void downloadsReceivedRecordingsThroughAShortLivedAddress() throws Exception {
    assertThat(browser.exchange("/admin/recordings", null, 200)).contains("아직 받은 기록이 없습니다");
    String name = "20261223-010203-" + UUID.randomUUID() + ".field";
    objects.put("recordings/" + name, new byte[1_234_567]);
    try {
      assertThat(browser.exchange("/admin/recordings", null, 200)).contains(name, "센서 기록", "1.2MB");
      browser.exchange("/admin/recordings/" + name, null, 303);
      assertThat(browser.response.getHeaders().getFirst("Location"))
          .contains("recordings/" + name, "X-Amz-Expires=300");
      browser.exchange("/admin/recordings/other.jpg", null, 404);
      new Browser(false).exchange("/admin/recordings/" + name, null, 403);
    } finally {
      objects.delete("recordings/" + name);
    }
  }

  @Test
  void checksOffRecordingsAndDownloadsOnlyWhatIsLeft() throws Exception {
    String report = "20261224-010203-" + UUID.randomUUID() + ".report";
    String field = "20261224-010204-" + UUID.randomUUID() + ".field";
    String handle = "/admin/recordings/handle", zip = "/admin/recordings/pending.zip";
    objects.put("recordings/" + report, "words".getBytes(UTF_8));
    objects.put("recordings/" + field, "steps".getBytes(UTF_8));
    try {
      assertThat(browser.exchange("/admin/recordings", null, 200))
          .contains("처리 안 된 것 2개", "모두 받기")
          .doesNotContain("처리한 것");
      assertThat(zipped()).isEqualTo(Map.of(report, "words", field, "steps"));

      browser.exchange(handle, "action=HANDLE&name=" + report, 303);
      assertThat(browser.exchange("/admin/recordings", null, 200))
          .contains("처리 안 된 것 1개", "처리한 것", report);
      assertThat(zipped()).isEqualTo(Map.of(field, "steps"));
      browser.exchange(handle, "action=HANDLE&name=" + report, 303);

      browser.exchange(handle, "action=ALL&shown=" + field + "&shown=" + report, 303);
      assertThat(browser.exchange("/admin/recordings", null, 200)).contains("모두 처리했습니다");
      browser.exchange(zip, null, 404);

      browser.exchange(handle, "action=REOPEN&name=" + report + "&name=" + field, 303);
      assertThat(zipped()).containsOnlyKeys(report, field);
      browser.exchange(handle, "action=HANDLE", 303);
      assertThat(zipped()).containsOnlyKeys(report, field);
      assertThat(
              jdbc.queryForList(
                  "select concat(action,' ',target_ref) from admin_audit where reason='RECORDING'",
                  String.class))
          .containsExactlyInAnyOrder(
              "HANDLE recordings/1", "HANDLE recordings/1", "REOPEN recordings/2");

      browser.exchange(handle, "action=HANDLE&name=other.jpg", 400);
      browser.exchange(handle, "action=DELETE&name=" + report, 400);
      browser.exchange(handle, "action=HANDLE&extra=1&name=" + report, 400);
      browser.exchange(handle, "name=" + report, 400);
      new Browser(false).exchange(handle, "action=HANDLE&name=" + report, 403);
      new Browser(false).exchange(zip, null, 403);
    } finally {
      objects.delete("recordings/" + report);
      objects.delete("recordings/" + field);
      jdbc.update("delete from handled_recordings where name in (?,?)", report, field);
      jdbc.update("delete from admin_audit where reason='RECORDING'");
    }
  }

  private Map<String, String> zipped() throws Exception {
    var files = new java.util.HashMap<String, String>();
    try (var socket = new java.net.Socket("localhost", port)) {
      socket.setSoTimeout(10000);
      socket
          .getOutputStream()
          .write(
              ("GET /admin/recordings/pending.zip HTTP/1.0\r\nHost: admin.test\r\nCookie: "
                      + browser.cookie
                      + "\r\nConnection: close\r\n\r\n")
                  .getBytes(UTF_8));
      byte[] raw = socket.getInputStream().readAllBytes();
      int split = new String(raw, ISO_8859_1).indexOf("\r\n\r\n");
      assertThat(new String(raw, 0, split, ISO_8859_1))
          .contains(" 200", "application/zip", "attachment; filename=\"recordings-");
      var zip =
          new java.util.zip.ZipInputStream(
              new java.io.ByteArrayInputStream(raw, split + 4, raw.length - split - 4));
      for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry())
        files.put(entry.getName(), new String(zip.readAllBytes(), UTF_8));
    }
    return files;
  }

  @Test
  void appointsAndDismissesASurveyorOnlyWithAPasskey() throws Exception {
    var rider = person("rider");
    String page = "/admin/people/" + rider.id();
    assertThat(browser.exchange(page, null, 200)).contains("조사 계정으로 지정");
    String form = "version=0&action=APPOINT&reason=SURVEY";
    browser.exchange(page + "/survey", form, 403);
    browser = login();
    confirm(rider.id(), "APPOINT", "SURVEY");
    browser.exchange(page + "/survey", form, 303);
    assertThat(
            api(HttpMethod.GET, "/api/me", rider.bearer(), null)
                .getBody()
                .path("surveyor")
                .asBoolean())
        .isTrue();
    assertThat(browser.exchange(page, null, 200)).contains("조사 해제");
    confirm(rider.id(), "APPOINT", "SURVEY");
    browser.exchange(page + "/survey", form, 409);
    confirm(rider.id(), "DISMISS", "SURVEY");
    browser.exchange(page + "/survey", "version=0&action=DISMISS&reason=SURVEY", 303);
    assertThat(api(HttpMethod.GET, "/api/me", rider.bearer(), null).getBody().has("surveyor"))
        .isFalse();
    browser.exchange(page + "/survey", "version=0&action=SUSPEND&reason=SURVEY", 400);
  }

  @Test
  void aSuspendedPersonCanStillEraseTheAccountAndTheBanRemains() throws Exception {
    var author = person("leaving");
    String page = "/admin/people/" + author.id();
    confirm(author.id(), "SUSPEND", "SPAM");
    browser.exchange(page + "/suspend", "version=0&action=SUSPEND&reason=SPAM", 303);
    assertThat(api(HttpMethod.DELETE, "/api/me", author.bearer(), null).getStatusCode().value())
        .isEqualTo(204);
    assertThat(jdbc.queryForObject("select count(*) from apple_bans", Integer.class)).isOne();
    assertThat(browser.exchange(page, null, 404)).contains("찾을 수 없습니다");
  }

  @Test
  void findsPeopleByNicknameAndCountsSignups() throws Exception {
    person("finder");
    assertThat(browser.exchange("/admin/people?nickname=Finder", null, 200))
        .contains(">finder</a>");
    assertThat(browser.exchange("/admin/people?nickname=nobody", null, 200)).contains("없습니다");
    assertThat(browser.exchange("/admin/stats", null, 200))
        .contains("가입자", "공유한 카드", "신고", "날짜별 가입")
        .containsPattern("<progress value=\"[1-9]");
    new Browser(false).exchange("/admin/stats", null, 403);
    new Browser(false).exchange("/admin/people", null, 403);
  }
}
