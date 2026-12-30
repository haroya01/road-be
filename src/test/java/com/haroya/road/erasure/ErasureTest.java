package com.haroya.road.erasure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.device.api.AppleErasure;
import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.moderation.api.CaseActions;
import com.haroya.road.moderation.api.CaseQuery;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.note.fixture.CardFixture;
import com.haroya.road.storage.api.PhotoObjects;
import com.haroya.road.storage.api.PhotoRetention;
import com.haroya.road.support.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class ErasureTest {
  @Autowired JdbcTemplate jdbc;
  @Autowired PhotoObjects objects;
  @Autowired TestS3 s3;
  @LocalServerPort int port;
  RestClient client;

  record User(String id, String mark, String token) {}

  User owner, other;
  final List<byte[]> encrypted = new ArrayList<>();
  final List<User> users = new ArrayList<>();
  final List<String> keys = new ArrayList<>();
  static final List<String> DELETE =
      List.of(
          "devices.id",
          "apple_identities.device",
          "device_records.device",
          "monthly_scores.device",
          "all_time_scores.device",
          "quest_completions.device",
          "ranking_exclusions.device",
          "ranking_reports.subject",
          "winter_entries.device",
          "notes.device_id",
          "note_likes.device_id",
          "community_posts.device_id",
          "community_blocks.blocker",
          "community_blocks.blocked",
          "community_agreements.device_id",
          "community_official_agreements.device_id",
          "cards.author",
          "card_likes.device_id",
          "people_flags.author",
          "flag_days.viewer",
          "flag_receipts.viewer",
          "flag_hides.viewer",
          "sightings.device_id",
          "push_devices.device",
          "suspensions.device",
          "surveyors.device",
          "survey_rides.device",
          "survey_rides.ride",
          "survey_stops.device",
          "survey_stops.ride",
          "blocks.blocker",
          "blocks.blocked");
  static final List<String> ANONYMOUS = List.of("reports.reporter", "ranking_reports.reporter");
  static final List<String> CASES =
      List.of(
          "moderation_cases.case_number",
          "moderation_decisions.case_number",
          "case_evidence.case_number");
  static final List<String> INDIRECT = List.of("flag_photos", "card_images", "sighting_photos");
  static final List<String> UNRELATED =
      List.of(
          "admin_operator",
          "admin_approvals",
          "admin_credentials",
          "admin_audit",
          "push_notices",
          "quests",
          "season_categories",
          "attest_keys",
          "observed_grants",
          "observed_keys",
          "observed_minutes",
          "observed_runs",
          "observed_spent",
          "observed_tallies",
          "observed_tickets",
          "observed_times",
          "attest_challenges",
          "finds",
          "open_lines",
          "published_times",
          "survey_edits",
          "odpt_feeds",
          "odpt_delays",
          "odpt_delay_steps",
          "odpt_station_imports",
          "odpt_station_info",
          "handled_recordings",
          "catalog_cards");

  @Test
  void everyDeviceReferenceHasARule() {
    var columns = new ArrayList<>(DELETE);
    columns.addAll(ANONYMOUS);
    columns.addAll(CASES);
    columns.add("devices.mark");
    assertThat(
            jdbc.queryForList(
                """
                select distinct concat(c.table_name,'.',c.column_name) from information_schema.columns c
                left join information_schema.key_column_usage k using(table_schema,table_name,column_name)
                where c.table_schema=database() and
                (c.column_type in ('binary(16)','varbinary(16)') or k.referenced_table_name='devices'
                 or c.column_name regexp 'device|account_id|author_id|viewer_id|reporter_id|mark')
            """,
                String.class))
        .containsExactlyInAnyOrderElementsOf(columns);
    assertThat(
            jdbc.queryForList(
                "select column_name from information_schema.columns where table_schema=database() and table_name='apple_revocations'",
                String.class))
        .containsExactlyInAnyOrder("id", "ciphertext", "retry_at", "expires_at");
    assertThat(
            jdbc.queryForList(
                "select column_name from information_schema.columns where table_schema=database() and table_name='apple_identities'",
                String.class))
        .containsExactlyInAnyOrder(
            "subject_hash", "device", "ticket_hash", "expires_at", "ciphertext", "authorized_at");
    var tables = new HashSet<>(UNRELATED);
    assertThat(
            jdbc.queryForList(
                "select column_name from information_schema.columns where table_schema=database() and table_name='apple_receipts'",
                String.class))
        .containsExactlyInAnyOrder("event_hash", "expires_at");
    assertThat(
            jdbc.queryForList(
                "select column_name from information_schema.columns where table_schema=database() and table_name='apple_bans'",
                String.class))
        .containsExactlyInAnyOrder("subject_hash", "created_at");
    tables.add("apple_bans");
    tables.add("apple_receipts");
    tables.add("apple_revocations");
    tables.addAll(INDIRECT);
    columns.forEach(c -> tables.add(c.split("[.]")[0]));
    assertThat(
            jdbc.queryForList(
                "select table_name from information_schema.tables where table_schema=database() and table_name<>'flyway_schema_history'",
                String.class))
        .containsExactlyInAnyOrderElementsOf(tables);
  }

  User user() {
    String nickname = UUID.randomUUID().toString().substring(0, 10);
    var result = DeviceFixture.issue(jdbc, nickname);
    var mark = result.get("mark").asString();
    var user =
        new User(
            jdbc.queryForObject(
                "select bin_to_uuid(id) from devices where mark=?", String.class, mark),
            mark,
            result.get("token").asString());
    byte[] ciphertext =
        UUID.randomUUID().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    jdbc.update(
        "insert into apple_identities(subject_hash,device,ciphertext,authorized_at) values(random_bytes(32),uuid_to_bin(?),?,1)",
        user.id,
        ciphertext);
    encrypted.add(ciphertext);
    users.add(user);
    return user;
  }

  @BeforeEach
  void setup() {
    client = RestClient.create("http://localhost:" + port + "/api");
    owner = user();
    other = user();
  }

  int call(User user, HttpMethod method, String path, Map<String, String> body) {
    var request = client.method(method).uri(path);
    if (user != null) request.headers(h -> h.setBearerAuth(user.token));
    if (body != null) request.body(body);
    return request.exchange((req, res) -> res.getStatusCode().value());
  }

  int erase(User user) {
    return call(user, HttpMethod.DELETE, "/me", null);
  }

  int report(User user, String path) {
    return call(
        user, HttpMethod.POST, path + "/reports", Map.of("reason", "spam", "note", user.mark));
  }

  @AfterEach
  void cleanup() {
    for (var u : users) {
      var numbers =
          jdbc.queryForList(
              "select distinct bin_to_uuid(case_number) from moderation_cases join reports using(kind,target) where reporter=uuid_to_bin(?)",
              String.class,
              u.id);
      for (String number : numbers) {
        jdbc.update("delete from moderation_decisions where case_number=uuid_to_bin(?)", number);
        jdbc.update(
            "delete from reports where (kind,target) in (select kind,target from moderation_cases where case_number=uuid_to_bin(?))",
            number);
        jdbc.update("delete from moderation_cases where case_number=uuid_to_bin(?)", number);
      }
    }
    for (var u : users) if (count("devices where mark=?", u.mark) > 0) erase(u);
    for (var data : encrypted)
      jdbc.update("delete from apple_revocations where ciphertext=?", data);
    keys.forEach(objects::delete);
  }

  int count(String from, Object... args) {
    return jdbc.queryForObject("select count(*) from " + from, Integer.class, args);
  }

  void absent(User u) {
    var columns = new ArrayList<>(DELETE);
    columns.addAll(ANONYMOUS);
    for (String column : columns) {
      var parts = column.split("[.]");
      assertThat(count(parts[0] + " where " + parts[1] + "=uuid_to_bin(?)", u.id))
          .as(column)
          .isZero();
    }
    for (String table : List.of("reports", "moderation_cases"))
      assertThat(count(table + " where target=?", u.mark)).isZero();
  }

  @Test
  void authenticationAndRepeat() {
    assertThat(erase(null)).isEqualTo(401);
    assertThat(erase(owner)).isEqualTo(204);
    assertThat(erase(owner)).isEqualTo(401);
    assertThat(call(owner, HttpMethod.GET, "/me", null)).isEqualTo(401);
    assertThat(call(other, HttpMethod.GET, "/people/" + owner.mark, null)).isEqualTo(404);
    absent(owner);
  }

  @Test
  void fourDistinctReportsSurviveAnonymousReporters() {
    String path = "/people/" + other.mark;
    for (User u : List.of(owner, user(), user())) {
      assertThat(report(u, path)).isEqualTo(204);
      assertThat(report(u, path)).isEqualTo(204);
      assertThat(erase(u)).isEqualTo(204);
    }
    assertThat(count("reports where target=? and reporter is null and note is null", other.mark))
        .isEqualTo(3);
    assertThat(count("devices where mark=? and moderation_hidden", other.mark)).isZero();
    assertThat(report(user(), path)).isEqualTo(204);
    assertThat(count("devices where mark=? and moderation_hidden", other.mark)).isOne();
    assertThat(erase(other)).isEqualTo(204);
    absent(other);
  }

  long note(User user, Long parent) {
    jdbc.update(
        "insert into notes(device_id,parent_id,category,body,created_at) values(uuid_to_bin(?),?,'chat','body',utc_timestamp())",
        user.id,
        parent);
    return jdbc.queryForObject(
        "select max(id) from notes where device_id=uuid_to_bin(?)", Long.class, user.id);
  }

  @RepeatedTest(4)
  void simultaneousReplyReportAndErase() throws Exception {
    long root = note(owner, null), foreign = note(other, null);
    var barrier = new CyclicBarrier(3);
    try (var pool = Executors.newFixedThreadPool(3)) {
      var erase =
          pool.submit(
              () -> {
                barrier.await();
                return erase(owner);
              });
      var report =
          pool.submit(
              () -> {
                barrier.await();
                return report(other, "/notes/" + root);
              });
      var reply =
          pool.submit(
              () -> {
                barrier.await();
                return call(
                    owner,
                    HttpMethod.POST,
                    "/notes/" + foreign + "/replies",
                    Map.of("body", "reply"));
              });
      assertThat(erase.get(15, TimeUnit.SECONDS)).isEqualTo(204);
      var status = report.get(15, TimeUnit.SECONDS);
      assertThat(status).isIn(204, 404);
      assertThat(reply.get(15, TimeUnit.SECONDS)).isIn(201, 401);
      absent(owner);
      assertThat(
              count(
                  "case_evidence join moderation_cases using(case_number) where kind='note' and target=?",
                  Long.toString(root)))
          .isEqualTo(status == 204 ? 1 : 0);
      assertThat(count("notes where id=?", foreign)).isOne();
    }
  }

  String photo(String prefix) {
    String key = prefix + UUID.randomUUID() + ".jpg";
    keys.add(key);
    objects.put(key, new byte[] {1, 2});
    return key;
  }

  long post(User user, Long parent) {
    jdbc.update(
        "insert into community_posts(device_id,post_number,parent_id,line_id,kind,body,created_at,expires_at) values(uuid_to_bin(?),1,?,'line','chat','thread',utc_timestamp(),utc_timestamp()+interval 1 day)",
        user.id,
        parent);
    return jdbc.queryForObject(
        "select id from community_posts where device_id=uuid_to_bin(?)", Long.class, user.id);
  }

  long flag(User u) {
    jdbc.update(
        "insert into people_flags(author,request_hash,station,title,body,created_at) values(uuid_to_bin(?),random_bytes(32),'s','title','flag',utc_timestamp())",
        u.id);
    return jdbc.queryForObject(
        "select id from people_flags where author=uuid_to_bin(?)", Long.class, u.id);
  }

  @Autowired ReportIntake intake;
  @Autowired TransactionTemplate tx;

  void submit(String type, long id) {
    tx.executeWithoutResult(
        s ->
            intake.accept(
                UUID.fromString(other.id), Kind.valueOf(type), Long.toString(id), "spam", null));
  }

  @Test
  void deletingThreadsArchivesOnlyReportedPostsAndReplies() {
    long root = note(owner, null), reply = note(other, root), plain = note(other, root);
    long thread = post(owner, null), child = post(other, thread);
    submit("NOTE", root);
    submit("NOTE", reply);
    submit("COMMUNITY", thread);
    submit("COMMUNITY", child);
    assertThat(call(other, HttpMethod.DELETE, "/notes/" + root, null)).isEqualTo(403);
    assertThat(call(owner, HttpMethod.DELETE, "/notes/" + root, null)).isEqualTo(204);
    assertThat(call(owner, HttpMethod.DELETE, "/community/" + thread, null)).isEqualTo(204);
    for (long id : List.of(root, reply)) assertThat(archived("note", id)).isOne();
    for (long id : List.of(thread, child)) assertThat(archived("community", id)).isOne();
    assertThat(archived("note", plain)).isZero();
    assertThat(count("notes where id=?", plain)).isZero();
  }

  private int archived(String kind, long id) {
    return count(
        "case_evidence join moderation_cases using(case_number) where kind=? and target=?",
        kind,
        Long.toString(id));
  }

  @Test
  void lockedFlagLeavesOnlyTitle() {
    long id = flag(owner);
    String key = photo("flags/" + id + "/");
    jdbc.update("insert into flag_photos values(?,?)", id, key);
    submit("FLAG", id);
    assertThat(erase(owner)).isEqualTo(204);
    assertThat(
            count(
                "case_evidence join moderation_cases using(case_number) where kind='flag' and target=? and body='title' and object_key is null",
                Long.toString(id)))
        .isOne();
    assertThat(s3.keys(key)).isEmpty();
  }

  @Test
  void allDataAndReportedReplies() throws Exception {
    String id = owner.id;
    jdbc.update(
        "insert into device_records values(uuid_to_bin(?),'[]','[]','[]',utc_timestamp(),1)", id);
    jdbc.update("insert into monthly_scores values(uuid_to_bin(?),'2026-12',1,1,1,1,1,true,1)", id);
    jdbc.update(
        "insert into quest_completions values(uuid_to_bin(?),'2026-12','2026-12-distance')", id);
    jdbc.update(
        "insert into all_time_scores values(uuid_to_bin(?),1),(uuid_to_bin(?),2)", id, other.id);
    jdbc.update("insert into ranking_exclusions values(uuid_to_bin(?))", id);
    jdbc.update("insert into winter_entries values(uuid_to_bin(?),'e',1,1,true,true,true)", id);
    jdbc.update(
        "insert into ranking_reports(reporter,subject,season_month,category,score,reported_at) values(uuid_to_bin(?),uuid_to_bin(?),'','allTimeStations',2,utc_timestamp()),(uuid_to_bin(?),uuid_to_bin(?),'','allTimeStations',1,utc_timestamp())",
        id,
        other.id,
        other.id,
        id);
    long root = note(owner, null), reply = note(other, root), foreign = note(other, null);
    submit("NOTE", root);
    submit("NOTE", reply);
    jdbc.update("insert into note_likes values(?,uuid_to_bin(?))", foreign, id);
    long thread = post(owner, null), child = post(other, thread);
    submit("COMMUNITY", child);
    jdbc.update("insert into community_agreements values(?,uuid_to_bin(?))", thread, id);
    jdbc.update(
        "insert into community_official_agreements values('line',utc_timestamp(),uuid_to_bin(?))",
        id);
    for (String table : List.of("blocks", "community_blocks")) {
      for (User u : users)
        jdbc.update(
            "insert into "
                + table
                + " values(uuid_to_bin(?),uuid_to_bin(?)"
                + (table.equals("blocks") ? ",utc_timestamp()" : "")
                + ")",
            u.id,
            u == owner ? other.id : id);
    }
    long card = new CardFixture(jdbc, UUID.fromString(id)).publish(Instant.EPOCH, "text");
    long another = new CardFixture(jdbc, UUID.fromString(other.id)).publish(Instant.EPOCH, "safe");
    jdbc.update("insert into card_likes values(?,uuid_to_bin(?))", another, id);
    submit("CARD", card);
    long flag = flag(owner), untouched = flag(other);
    String kept = photo("flags/" + flag + "/");
    jdbc.update("insert into flag_photos values(?,?)", flag, kept);
    submit("FLAG", flag);
    jdbc.update("insert into flag_days values(uuid_to_bin(?),1)", id);
    jdbc.update(
        "insert into flag_receipts(viewer,flag,day,slot,received_at,expires_day) values(uuid_to_bin(?),?,1,'F',1,8),(uuid_to_bin(?),?,1,'F',1,8)",
        id,
        untouched,
        other.id,
        flag);
    jdbc.update("update flag_receipts set reported_opened=true,opened_day=1 where flag=?", flag);
    jdbc.update(
        "insert into sightings(device_id,type_id,submitted_at,submission_day,daily_number) values(uuid_to_bin(?),'type',utc_timestamp(),curdate(),1)",
        id);
    String full = photo("sightings/1/"), thumb = photo("sightings/1/");
    jdbc.update(
        "insert into sighting_photos select id,?,? from sightings where device_id=uuid_to_bin(?)",
        full,
        thumb,
        id);
    assertThat(measuredErase(owner)).isBetween(1, 51);
    absent(owner);
    assertThat(count("ranking_reports where reporter is null and subject=uuid_to_bin(?)", other.id))
        .isOne();
    assertThat(
            count("all_time_scores where device=uuid_to_bin(?) and all_time_stations=2", other.id))
        .isOne();
    assertThat(count("notes where id=?", foreign)).isOne();
    assertThat(count("notes where id=?", reply)).isZero();
    assertThat(count("community_posts where id=?", child)).isZero();
    assertThat(count("cards where id=?", another)).isOne();
    assertThat(count("people_flags where id=?", untouched)).isOne();
    assertThat(count("flag_receipts where flag=?", flag)).isZero();
    assertThat(
            count(
                "case_evidence join moderation_cases using(case_number) where (kind='note' and target in (?,?)) or (kind='community' and target=?) or (kind='card' and target=?) or (kind='flag' and target=?)",
                root,
                reply,
                child,
                card,
                flag))
        .isEqualTo(5);
    assertThat(
            count(
                "case_evidence join moderation_cases using(case_number) where kind='community' and target=?",
                thread))
        .isZero();
    assertThat(s3.keys(kept)).containsExactly(kept);
    for (String key : List.of(full, thumb)) assertThat(s3.keys(key)).isEmpty();
    for (String path :
        List.of(
            "/cards/" + card + "/back/0",
            "/flags/" + flag + "/photo",
            "/notes/" + root + "/replies"))
      assertThat(call(other, HttpMethod.GET, path, null)).as(path).isEqualTo(404);
  }

  @Test
  void archivedStoryDisappearsFromBothPublicFeeds(@Autowired TestClock clock) {
    clock.set(Instant.parse("2026-12-01T01:00:00Z"));
    long card =
        new CardFixture(jdbc, UUID.fromString(owner.id)).publish(clock.instant(), "reported story");
    long safe =
        new CardFixture(jdbc, UUID.fromString(other.id)).publish(clock.instant(), "other story");
    submit("CARD", card);
    assertThat(stories("new")).contains(card, safe);
    assertThat(erase(owner)).isEqualTo(204);
    for (String order : List.of("new", "popular"))
      assertThat(stories(order)).contains(safe).doesNotContain(card);
    assertThat(
            count(
                "case_evidence join moderation_cases using(case_number) where kind='card' and target=?",
                Long.toString(card)))
        .isOne();
  }

  List<Long> stories(String order) {
    var items =
        client
            .get()
            .uri("/cards/stories?sort=" + order)
            .retrieve()
            .body(JsonNode.class)
            .path("items");
    var ids = new ArrayList<Long>();
    for (var item : items) ids.add(item.get("id").asLong());
    return ids;
  }

  @Test
  void profileHistorySurvivesUntilNinetyDaysAfterTheLaterEvent(
      @Autowired CaseActions actions,
      @Autowired CaseQuery query,
      @Autowired PhotoRetention retention,
      @Autowired TestClock clock) {
    var now = Instant.parse("2027-01-01T00:00:00Z");
    clock.set(now);
    String name = nickname(owner);
    assertThat(report(other, "/people/" + owner.mark)).isEqualTo(204);
    var number =
        UUID.fromString(
            jdbc.queryForObject(
                "select bin_to_uuid(case_number) from moderation_cases where target=? and kind='profile'",
                String.class,
                owner.mark));
    tx.executeWithoutResult(s -> actions.decide(number, 1, CaseActions.Decision.DISMISS));
    jdbc.update("update devices set nickname='changed' where mark=?", owner.mark);
    var third = user();
    assertThat(report(third, "/people/" + owner.mark)).isEqualTo(204);
    clock.set(now.plusSeconds(90 * 86400));
    retention.purge();
    var old = query.history(number, 1, 0);
    assertThat(old.reports().getFirst().note()).isNull();
    assertThat(old.reports().getFirst().reportedNickname()).isEqualTo(name);
    assertThat(old.decision().decision()).isEqualTo(CaseActions.Decision.DISMISS);
    assertThat(query.history(number, 2, 0).reports().getFirst().note()).isEqualTo(third.mark);
    assertThat(erase(owner)).isEqualTo(204);
    clock.set(now.plusSeconds(100 * 86400));
    tx.executeWithoutResult(
        s ->
            actions.decide(
                number, actions.lock(number).orElseThrow().version(), CaseActions.Decision.CLOSE));
    var expiry = clock.instant().plusSeconds(90 * 86400);
    clock.set(expiry.minusMillis(1));
    retention.purge();
    assertThat(query.history(number, 2, 0).reports().getFirst().reportedNickname())
        .isEqualTo("changed");
    clock.set(expiry);
    retention.purge();
    for (int round : List.of(1, 2)) {
      var entry = query.history(number, round, 0).reports().getFirst();
      assertThat(entry.reportedNickname()).isNull();
      assertThat(entry.note()).isNull();
      assertThat(entry.reason()).isEqualTo("spam");
    }
    assertThat(query.detail(number).orElseThrow().total()).isEqualTo(2);
    assertThat(count("case_evidence where case_number=uuid_to_bin(?)", number.toString())).isZero();
  }

  @Test
  void withdrawKeepsFrontAndBackWithoutThumbnail() {
    long card = new CardFixture(jdbc, UUID.fromString(owner.id)).publish(Instant.EPOCH, "reported");
    String prefix = "cards/" + card + "/";
    String front = photo(prefix), thumb = photo(prefix);
    jdbc.update(
        "insert into card_images(card_id,role,position,object_key) values(?,'front',0,?),(?,'thumb',0,?)",
        card,
        front,
        card,
        thumb);
    submit("CARD", card);
    assertThat(call(owner, HttpMethod.DELETE, "/cards/" + card, null)).isEqualTo(204);
    assertThat(
            jdbc.queryForList(
                "select object_key from case_evidence join moderation_cases using(case_number) where kind='card' and target=? order by position",
                String.class,
                Long.toString(card)))
        .containsExactly(front, prefix + "back-0.jpg");
    assertThat(s3.keys(thumb)).isEmpty();
    assertThat(s3.keys(front)).containsExactly(front);
    assertThat(call(owner, HttpMethod.DELETE, "/cards/" + card, null)).isEqualTo(404);
  }

  @Test
  void onlyTheReportedNicknameIsKeptAsEvidence() {
    String reported = nickname(owner), unreported = nickname(other);
    assertThat(report(other, "/people/" + owner.mark)).isEqualTo(204);
    jdbc.update("update devices set nickname='changed' where mark=?", owner.mark);
    assertThat(report(other, "/people/" + owner.mark)).isEqualTo(204);
    assertThat(erase(owner)).isEqualTo(204);
    absent(owner);
    assertThat(count("case_evidence where body=? and object_key is null", reported)).isOne();
    assertThat(count("case_evidence where body like concat('%',?,'%')", owner.mark)).isZero();
    assertThat(erase(other)).isEqualTo(204);
    assertThat(count("case_evidence where body=?", unreported)).isZero();
  }

  String nickname(User user) {
    return jdbc.queryForObject(
        "select nickname from devices where mark=?", String.class, user.mark);
  }

  @ParameterizedTest
  @ValueSource(strings = {"http", "apple"})
  void rollbackKeepsOriginalsAndPhotos(String source, @Autowired ApplicationEventPublisher events) {
    long flag = flag(owner);
    String key = photo("flags/" + flag + "/");
    jdbc.update("insert into flag_photos values(?,?)", flag, key);
    var root = note(owner, null);
    submit("NOTE", root);
    jdbc.execute(
        "create table stop_erasure (id binary(16) primary key, foreign key(id) references devices(id))");
    try {
      jdbc.update("insert into stop_erasure values(uuid_to_bin(?))", owner.id);
      if (source.equals("apple")) {
        var device = new CurrentDevice(UUID.fromString(owner.id), nickname(owner), owner.mark);
        var transaction = new TransactionTemplate(tx.getTransactionManager());
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        assertThatThrownBy(
                () ->
                    transaction.executeWithoutResult(
                        status -> events.publishEvent(new AppleErasure.Requested(device))))
            .hasRootCauseInstanceOf(java.sql.SQLIntegrityConstraintViolationException.class);
      } else {
        assertThat(erase(owner)).isEqualTo(500);
      }
      assertThat(count("devices where id=uuid_to_bin(?)", owner.id)).isOne();
      assertThat(count("apple_revocations where ciphertext=?", encrypted.getFirst())).isZero();
      assertThat(count("notes where id=?", root)).isOne();
      assertThat(count("flag_photos where flag=?", flag)).isOne();
      assertThat(
              count(
                  "case_evidence join moderation_cases using(case_number) where kind='note' and target=?",
                  root))
          .isZero();
      assertThat(objects.get(key)).isPresent();
    } finally {
      jdbc.execute("drop table stop_erasure");
    }
    assertThat(erase(owner)).isEqualTo(204);
    assertThat(s3.keys(key)).isEmpty();
  }

  int queries(int size) throws Exception {
    User u = user();
    for (int i = 0; i < size; i++) submit("NOTE", note(u, null));
    return measuredErase(u);
  }

  int measuredErase(User u) throws Exception {
    try (var output = new RequestOutput()) {
      var response =
          client
              .delete()
              .uri("/me")
              .headers(h -> h.setBearerAuth(u.token))
              .retrieve()
              .toBodilessEntity();
      return output.find(response.getHeaders().get("X-Request-Id"), 204).get("sql_count").asInt();
    }
  }

  @Test
  void constantSql() throws Exception {
    int one = queries(1);
    assertThat(one).isBetween(1, 51);
    assertThat(queries(32)).isEqualTo(one);
  }

  @Test
  void concurrentDeletesInvalidateTheSameCredential() throws Exception {
    var gate = new CyclicBarrier(2);
    try (var pool = Executors.newFixedThreadPool(2)) {
      Callable<Integer> action =
          () -> {
            gate.await();
            return erase(owner);
          };
      var first = pool.submit(action);
      var second = pool.submit(action);
      assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(204, 401);
    }
  }

  @Test
  void reporterAndRankingCanDisappearDuringSubmission() throws Exception {
    jdbc.update(
        "insert into monthly_scores values(uuid_to_bin(?),'2026-12',1,1,1,1,1,true,1)", other.id);
    jdbc.update("insert into all_time_scores values(uuid_to_bin(?),2)", other.id);
    var gate = new CyclicBarrier(3);
    try (var pool = Executors.newFixedThreadPool(3)) {
      var erase =
          pool.submit(
              () -> {
                gate.await();
                return erase(owner);
              });
      var eraseTarget =
          pool.submit(
              () -> {
                gate.await();
                return erase(other);
              });
      var report =
          pool.submit(
              () -> {
                gate.await();
                return call(
                    owner,
                    HttpMethod.POST,
                    "/rankings/reports",
                    Map.of("category", "allTimeStations", "mark", other.mark));
              });
      assertThat(erase.get(15, TimeUnit.SECONDS)).isEqualTo(204);
      assertThat(eraseTarget.get(15, TimeUnit.SECONDS)).isEqualTo(204);
      assertThat(report.get(15, TimeUnit.SECONDS)).isIn(204, 400, 401);
      absent(owner);
      absent(other);
    }
  }

  @Test
  void notebookCardsAndPersonalHidesLeaveWithTheirDevices() {
    assertThat(
            call(
                owner,
                HttpMethod.POST,
                "/flags/notebook",
                Map.of(
                    "station",
                    "s005093",
                    "requestId",
                    UUID.randomUUID().toString(),
                    "title",
                    "title",
                    "body",
                    "body")))
        .isEqualTo(201);
    var id =
        jdbc.queryForObject(
            "select id from people_flags where author=uuid_to_bin(?)", Long.class, owner.id);
    client
        .post()
        .uri("/flags/{id}/hide", id)
        .headers(h -> h.setBearerAuth(other.token))
        .body(Map.of("report", false, "note", ""))
        .retrieve()
        .toBodilessEntity();
    assertThat(count("flag_hides where flag=?", id)).isOne();
    assertThat(erase(other)).isEqualTo(204);
    assertThat(count("flag_hides where flag=?", id)).isZero();
    assertThat(erase(owner)).isEqualTo(204);
    assertThat(count("people_flags where id=?", id)).isZero();
  }
}
