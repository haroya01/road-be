package com.haroya.road.admin;

import static com.haroya.road.admin.VirtualPasskey.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.legacy.api.NoteReview;
import com.haroya.road.legacy.fixture.NoteFixture;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.moderation.fixture.ReportFixture;
import com.haroya.road.note.api.CardReview;
import com.haroya.road.note.fixture.CardFixture;
import com.haroya.road.storage.api.PhotoObjects;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.TestS3;
import java.util.*;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

@IntegrationTest
@TestPropertySource(
    properties = {
      "road.admin.enabled=true",
      "road.admin.host=admin.test",
      "road.admin.internal-port=0",
      "road.admin.approval-dir=build/approval-test"
    })
class AdminCasesTest extends AdminWebTest {
  static final String ROOT = "/admin/cases";
  @Autowired ReportIntake reports;
  @Autowired TransactionTemplate tx;
  @Autowired CardReview cards;
  @Autowired NoteReview notes;
  @Autowired TestS3 s3;
  @Autowired PhotoObjects objects;
  CardFixture cardFixture;
  NoteFixture noteFixture;
  final UUID owner = UUID.randomUUID();
  final String mark = owner.toString().replace("-", "").substring(0, 16);
  final List<UUID> viewers = new ArrayList<>();
  Browser browser;
  VirtualPasskey key;
  String object;

  void device(UUID id, String name) {
    jdbc.update(
        "insert into devices(id,token_hash,nickname,nickname_key,mark,created_at) values(uuid_to_bin(?),random_bytes(32),?,?,?,utc_timestamp())",
        id.toString(),
        name,
        id.toString(),
        id.toString().replace("-", "").substring(0, 16));
  }

  @BeforeEach
  void setup() throws Exception {
    cardFixture = new CardFixture(jdbc, owner);
    noteFixture = new NoteFixture(jdbc, tx, owner);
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
    key = new VirtualPasskey();
    for (String path : List.of("/enroll/register", "/enroll/confirm"))
      inside.exchange(path + "/verify", key.answer(inside.options(path), INTERNAL, true), 204);
    browser = login();
    device(owner, "<nick>");
    for (int i = 0; i < 4; i++) {
      UUID id = UUID.randomUUID();
      viewers.add(id);
      device(id, "viewer");
    }
  }

  Browser login() throws Exception {
    var b = new Browser(false);
    b.exchange("/admin/auth/verify", key.answer(b.options("/admin/auth"), PUBLIC, true), 204);
    b.page();
    return b;
  }

  @AfterEach
  void cleanup() {
    cardFixture.cleanup();
    jdbc.update("delete from notes where device_id=uuid_to_bin(?)", owner.toString());
    noteFixture.cleanup();
    for (UUID id : viewers) {
      ReportFixture.cleanup(jdbc, id);
      jdbc.update("delete from flag_receipts where viewer=uuid_to_bin(?)", id.toString());
      jdbc.update("delete from devices where id=uuid_to_bin(?)", id.toString());
    }
    jdbc.update(
        "delete from flag_photos where flag in (select id from people_flags where author=uuid_to_bin(?))",
        owner.toString());
    jdbc.update("delete from people_flags where author=uuid_to_bin(?)", owner.toString());
    jdbc.update("delete from community_posts where device_id=uuid_to_bin(?)", owner.toString());
    jdbc.update("delete from devices where id=uuid_to_bin(?)", owner.toString());
    if (object != null) objects.delete(object);
  }

  String report(Kind kind, String target, int index) {
    tx.executeWithoutResult(
        s ->
            reports.accept(
                viewers.get(index),
                kind,
                target,
                kind == Kind.FLAG ? null : index == 0 ? "spam" : "abuse",
                "<script>private-note</script>" + "x".repeat(460)));
    return ROOT
        + "/"
        + jdbc.queryForObject(
            "select bin_to_uuid(case_number) from moderation_cases where kind=? and target=?",
            String.class,
            kind.name().toLowerCase(Locale.ROOT),
            target);
  }

  String get(String path) throws Exception {
    return browser.exchange(path, null, 200);
  }

  String field(String html, String name) {
    var m = Pattern.compile("name=\"" + name + "\" value=\"([^\"]+)\"").matcher(html);
    assertThat(m.find()).as(name).isTrue();
    return m.group(1);
  }

  String form(String path, String action, String reason) throws Exception {
    var html = get(path);
    return "operation="
        + field(html, "operation")
        + "&version="
        + field(html, "version")
        + "&action="
        + action
        + "&reason="
        + reason;
  }

  String number(String path) {
    return path.substring(ROOT.length() + 1);
  }

  void send(String path, String form, int status) throws Exception {
    browser.exchange(path + "/decision", form, status);
    if (status == 303)
      assertThat(browser.response.getHeaders().getFirst("Location")).isEqualTo(path);
  }

  void reauth(String path, String reason) throws Exception {
    var target =
        new AdminSession.Target(
            UUID.fromString(number(path)),
            Long.valueOf(field(get(path), "version")),
            "RESTORE",
            reason);
    var options =
        JSON.readTree(
            browser.exchange("/admin/reauth/options", JSON.writeValueAsString(target), 200));
    browser.exchange("/admin/reauth/verify", key.answer(options, PUBLIC, true), 204);
  }

  int count(String path, String action) {
    return jdbc.queryForObject(
        "select count(*) from admin_audit where target_ref=? and action=?",
        Integer.class,
        number(path),
        action);
  }

  @Test
  void inbox() throws Exception {
    int reads = s3.reads();
    assertThat(get(ROOT))
        .contains(
            "애플 연결 해제 키 없음 · 대기 0건",
            "ODPT 일반 없음 · 챌린지 없음",
            "신고가 없습니다",
            ">노선 글</option>",
            ">사람 깃발</option>");
    var ids = new ArrayList<String>();
    for (int i = 0; i < 21; i++) {
      ids.add(report(Kind.CARD, String.valueOf(i + 1), 0));
      if (i == 0 || i == 19) {
        browser.measure(i == 0 ? "cases-one" : "cases-full");
        assertThat(get(ROOT))
            .containsOnlyOnce(ids.getFirst())
            .doesNotContain("다음 20건", "private-note", "<img");
      }
    }
    Collections.sort(ids);
    String html = get(ROOT);
    assertThat(html)
        .containsSubsequence(ids.subList(0, 20).toArray(String[]::new))
        .doesNotContain(ids.getLast());
    var next = Pattern.compile("href=\"([^\"]+)\"[^>]*>다음 20건").matcher(html);
    assertThat(next.find()).isTrue();
    assertThat(get(next.group(1).replace("&amp;", "&")))
        .contains(ids.getLast())
        .doesNotContain(ids.getFirst(), "다음 20건");
    String note = report(Kind.NOTE, "1", 0);
    assertThat(get(ROOT + "?kind=NOTE")).contains(note).doesNotContain(ids.getFirst());
    assertThat(s3.reads()).isEqualTo(reads);
    browser.exchange(ROOT + "?cursor=bad", null, 400);
  }

  boolean cardHidden(long id) {
    return tx.execute(s -> cards.inspect(id).orElseThrow().moderationHidden());
  }

  @Test
  void cardEvidenceHideAndRestore() throws Exception {
    long id = cardFixture.publish(start, "<message>");
    String path = report(Kind.CARD, Long.toString(id), 0);
    int reads = s3.reads();
    assertThat(get(path))
        .contains("카드 · 공개", "숨김 확정", "기각 확정")
        .contains("/photo")
        .doesNotContain("label&gt;", "message&gt;");
    browser.measure("cases-card-detail");
    assertThat(get(path + "?open=true"))
        .contains("&lt;label&gt;", "&lt;message&gt;")
        .contains("사진 보기", "/photo")
        .doesNotContain("<message>", "<img", "back-0.jpg", mark);
    browser.exchange(path + "/photo", "caseNumber=" + number(path) + "&version=1&position=2", 404);
    assertThat(s3.reads()).isEqualTo(reads);
    assertThat(count(path, "VIEW_PHOTO")).isZero();

    String hide = form(path, "HIDE", "SPAM");
    browser.measure("cases-card-visibility");
    send(path, hide, 303);
    browser.measure("cases-card-replay");
    send(path, hide, 303);
    send(path, hide.replace("SPAM", "ABUSE"), 409);
    assertThat(count(path, "HIDE")).isOne();
    assertThat(cardHidden(id)).isTrue();
    assertThat(get(path + "?open=true"))
        .contains("카드 · 숨김", "수동 숨김", "&lt;message&gt;", "패스키 확인 후 복원")
        .contains("/photo")
        .doesNotContain("기각 확정");

    String restore = form(path, "RESTORE", "SAFE");
    send(path, restore, 403);
    reauth(path, "INSUFFICIENT");
    send(path, restore, 403);
    assertThat(cardHidden(id)).isTrue();
    assertThat(count(path, "RESTORE")).isZero();
    reauth(path, "SAFE");
    browser.measure("cases-card-visibility");
    send(path, restore, 303);
    send(path, restore, 303);
    assertThat(count(path, "RESTORE")).isOne();
    assertThat(cardHidden(id)).isFalse();
    assertThat(get(path)).contains("카드 · 공개", "복원 ·").doesNotContain("/decision");
  }

  @Test
  void dismissCardWithoutMessage() throws Exception {
    long id = cardFixture.publish(start, null);
    String path = report(Kind.CARD, Long.toString(id), 0);
    assertThat(get(path + "?open=true")).contains("&lt;label&gt;</p>");
    String dismiss = form(path, "DISMISS", "SAFE");
    browser.measure("cases-card-dismiss");
    send(path, dismiss, 303);
    send(path, dismiss, 303);
    assertThat(count(path, "DISMISS")).isOne();
    assertThat(cardHidden(id)).isFalse();
    assertThat(get(path)).contains("기각 ·", "카드 · 공개").doesNotContain("/decision");
  }

  @Test
  void cardVersionConflictAndConcurrentDecisions() throws Exception {
    long id = cardFixture.publish(start, null);
    concurrentDismiss(Kind.CARD, Long.toString(id));
    assertThat(cardHidden(id)).isFalse();
  }

  @Test
  void withdrawnCardCanOnlyBeClosed() throws Exception {
    long id = cardFixture.publish(start, "<message>");
    String path = report(Kind.CARD, Long.toString(id), 0);
    String hide = form(path, "HIDE", "SPAM");
    cardFixture.cleanup();
    jdbc.update("delete from notes where device_id=uuid_to_bin(?)", owner.toString());
    send(path, hide, 409);
    assertThat(get(path + "?open=true"))
        .contains("대상 없음", "종결 확정")
        .doesNotContain("message&gt;", "숨김 확정", "기각 확정");
    send(path, form(path, "CLOSE", "GONE"), 303);
  }

  @Test
  void cardAndAuditFailuresRollBackAllWrites() throws Exception {
    long id = cardFixture.publish(start, null);
    String path = report(Kind.CARD, Long.toString(id), 0);
    String hide = form(path, "HIDE", "SPAM");
    try (var ignored = cardFixture.rejectHide()) {
      send(path, hide, 500);
    }
    assertRolledBack(path);
    assertThat(cardHidden(id)).isFalse();
    failAudit(path, hide);
    assertRolledBack(path);
    assertThat(cardHidden(id)).isFalse();
    send(path, hide, 303);
    assertThat(cardHidden(id)).isTrue();
  }

  boolean noteHidden(long id) {
    return tx.execute(s -> notes.inspect(id).orElseThrow().hidden());
  }

  @Test
  void noteEvidenceHideAndRestoreOnlyReportedReply() throws Exception {
    long root = noteFixture.write(null, "parent-body");
    long id = noteFixture.write(root, "<reply>");
    long sibling = noteFixture.write(root, "sibling-body");
    String path = report(Kind.NOTE, Long.toString(id), 0);
    assertThat(get(path))
        .contains("답글 · 공개", "숨김 확정", "기각 확정")
        .doesNotContain("reply&gt;", "/photo");
    browser.measure("cases-note-detail");
    assertThat(get(path + "?open=true"))
        .contains("&lt;reply&gt;")
        .doesNotContain(
            "<reply>",
            "parent-body",
            "sibling-body",
            "s000001",
            "72d0b41dc2",
            mark,
            "nick",
            "/photo");
    browser.exchange(path + "/photo", "caseNumber=" + number(path) + "&version=1", 404);
    assertThat(count(path, "VIEW_PHOTO")).isZero();

    String hide = form(path, "HIDE", "SPAM");
    browser.measure("cases-note-reply-visibility");
    send(path, hide, 303);
    browser.measure("cases-note-replay");
    send(path, hide, 303);
    send(path, hide.replace("SPAM", "ABUSE"), 409);
    assertThat(count(path, "HIDE")).isOne();
    assertThat(noteHidden(id)).isTrue();
    assertThat(noteHidden(root)).isFalse();
    assertThat(noteHidden(sibling)).isFalse();
    assertThat(get(path + "?open=true"))
        .contains("답글 · 숨김", "수동 숨김", "&lt;reply&gt;", "패스키 확인 후 복원")
        .doesNotContain("기각 확정", "/photo");

    String restore = form(path, "RESTORE", "SAFE");
    send(path, restore, 403);
    reauth(path, "INSUFFICIENT");
    send(path, restore, 403);
    assertThat(noteHidden(id)).isTrue();
    assertThat(count(path, "RESTORE")).isZero();
    reauth(path, "SAFE");
    browser.measure("cases-note-reply-visibility");
    send(path, restore, 303);
    send(path, restore, 303);
    assertThat(count(path, "RESTORE")).isOne();
    assertThat(noteHidden(id)).isFalse();
    assertThat(get(path)).contains("답글 · 공개", "복원 ·").doesNotContain("/decision");
  }

  @Test
  void dismissOriginalNote() throws Exception {
    long id = noteFixture.write(null, "<original>");
    String path = report(Kind.NOTE, Long.toString(id), 0);
    assertThat(get(path + "?open=true")).contains("원글 · 공개", "&lt;original&gt;");
    String dismiss = form(path, "DISMISS", "SAFE");
    browser.measure("cases-note-dismiss");
    send(path, dismiss, 303);
    send(path, dismiss, 303);
    assertThat(count(path, "DISMISS")).isOne();
    assertThat(noteHidden(id)).isFalse();
    assertThat(get(path)).contains("기각 ·", "원글 · 공개").doesNotContain("/decision");
  }

  @Test
  void noteVersionConflictAndConcurrentDecisions() throws Exception {
    long id = noteFixture.write(null, "original");
    concurrentDismiss(Kind.NOTE, Long.toString(id));
    assertThat(noteHidden(id)).isFalse();
  }

  @Test
  void deletedNoteCanOnlyBeClosed() throws Exception {
    long id = noteFixture.write(null, "deleted-body");
    String path = report(Kind.NOTE, Long.toString(id), 0);
    String hide = form(path, "HIDE", "SPAM");
    noteFixture.cleanup();
    send(path, hide, 409);
    assertThat(get(path + "?open=true"))
        .contains("대상 없음", "종결 확정")
        .doesNotContain("deleted-body", "숨김 확정", "기각 확정", "패스키 확인 후 복원");
    send(path, form(path, "CLOSE", "GONE"), 303);
    assertThat(count(path, "CLOSE")).isOne();
  }

  @Test
  void noteAndAuditFailuresRollBackAllWrites() throws Exception {
    long id = noteFixture.write(null, "original");
    String path = report(Kind.NOTE, Long.toString(id), 0);
    String hide = form(path, "HIDE", "SPAM");
    try (var ignored = noteFixture.rejectHide()) {
      send(path, hide, 500);
    }
    assertRolledBack(path);
    assertThat(noteHidden(id)).isFalse();
    failAudit(path, hide);
    assertRolledBack(path);
    assertThat(noteHidden(id)).isFalse();
    browser.measure("cases-note-visibility");
    send(path, hide, 303);
    assertThat(noteHidden(id)).isTrue();
    assertThat(get(path)).contains("원글 · 숨김");
  }

  @Test
  void profileReviewAndRestore() throws Exception {
    String path = report(Kind.PROFILE, mark, 0);
    new Browser(false).exchange(path, null, 403);
    new Browser(true).exchange(path, null, 404);
    browser.measure("cases-detail");
    String html = get(path);
    assertThat(html)
        .contains("스팸", "본문", "숨김 확정", "기각 확정")
        .doesNotContain("private-note", mark, "nick", viewers.getFirst().toString());
    assertThat(get(path + "?open=true"))
        .contains("&lt;nick&gt;", "&lt;script&gt;private-note")
        .doesNotContain("<script>private-note", mark);
    String hide = form(path, "HIDE", "SPAM");
    send(path, hide.replace("SPAM", ""), 400);
    send(path, hide.replace("SPAM", "SAFE"), 400);
    browser.measure("cases-hide");
    send(path, hide, 303);
    send(path, hide, 303);
    send(path, hide.replace("SPAM", "ABUSE"), 409);
    send(path, hide.replace("version=1", "version=2"), 409);
    assertThat(count(path, "HIDE")).isOne();
    assertThat(
            jdbc.queryForMap(
                "select reason,previous_result,outcome from admin_audit where target_ref=? and action='HIDE'",
                number(path)))
        .containsEntry("reason", "SPAM")
        .containsEntry("previous_result", "PENDING/NONE/1")
        .containsEntry("outcome", "CLOSED/MANUAL/2");
    assertThat(hidden()).isTrue();
    assertThat(get(ROOT + "?queue=HIDDEN")).contains(path);
    assertThat(get(path)).contains("수동 숨김", "복원", "스팸");
    String restore = form(path, "RESTORE", "SAFE");
    send(path, restore, 403);
    reauth(path, "INSUFFICIENT");
    send(path, restore, 403);
    reauth(path, "SAFE");
    send(path, restore, 303);
    send(path, restore, 303);
    assertThat(count(path, "RESTORE")).isOne();
    assertThat(hidden()).isFalse();
    assertThat(get(ROOT + "?queue=CLOSED")).contains(path);
    assertThat(get(path)).contains("복원 ·", "이전 회차", "다음 미처리");
    browser.exchange(ROOT + "?next=true", null, 200);
    report(Kind.PROFILE, mark, 1);
    browser.exchange(ROOT + "?next=true", null, 303);
    assertThat(browser.response.getHeaders().getFirst("Location")).isEqualTo(path);
    assertThat(get(path + "?round=1&open=true")).contains("private-note", "숨김");
  }

  boolean hidden() {
    return jdbc.queryForObject(
        "select moderation_hidden from devices where mark=?", Boolean.class, mark);
  }

  @Test
  void recoveryInvalidatesFreshRestoreProof() throws Exception {
    String path = report(Kind.PROFILE, mark, 0);
    send(path, form(path, "HIDE", "SPAM"), 303);
    String restore = form(path, "RESTORE", "SAFE");
    reauth(path, "SAFE");
    new Browser(true).approve(issue("RECOVER"), 200);
    send(path, restore, 403);
    assertThat(count(path, "REAUTH")).isOne();
    assertThat(count(path, "RESTORE")).isZero();
    assertThat(hidden()).isTrue();
  }

  @Test
  void restoreProofExpiresAtSixtySecondsWhileTheSessionRemainsValid() throws Exception {
    String path = report(Kind.PROFILE, mark, 0);
    send(path, form(path, "HIDE", "SPAM"), 303);
    String restore = form(path, "RESTORE", "SAFE");
    reauth(path, "SAFE");
    clock.set(start.plusSeconds(60));
    send(path, restore, 403);
    assertThat(hidden()).isTrue();
    assertThat(count(path, "RESTORE")).isZero();
    reauth(path, "SAFE");
    clock.set(start.plusSeconds(120).minusNanos(1));
    send(path, restore, 303);
    assertThat(hidden()).isFalse();
    assertThat(count(path, "RESTORE")).isOne();
  }

  @Test
  void rolledBackRestoreStillConsumesProofAndRequiresReauthentication() throws Exception {
    String path = report(Kind.PROFILE, mark, 0);
    send(path, form(path, "HIDE", "SPAM"), 303);
    String restore = form(path, "RESTORE", "SAFE");
    reauth(path, "SAFE");
    jdbc.execute(
        "alter table devices add constraint fail_restore check (moderation_hidden=true or mark!='"
            + mark
            + "')");
    try {
      send(path, restore, 500);
    } finally {
      jdbc.execute("alter table devices drop check fail_restore");
    }
    send(path, restore, 403);
    assertThat(hidden()).isTrue();
    assertThat(count(path, "RESTORE")).isZero();
    assertThat(field(get(path), "version")).isEqualTo("2");
    reauth(path, "SAFE");
    send(path, restore, 303);
    assertThat(hidden()).isFalse();
    assertThat(count(path, "RESTORE")).isOne();
  }

  @Test
  void twoTabsAndNewReport() throws Exception {
    concurrentDismiss(Kind.PROFILE, mark);
    assertThat(hidden()).isFalse();
  }

  void concurrentDismiss(Kind kind, String target) throws Exception {
    String path = report(kind, target, 0);
    var old = form(path, "DISMISS", "SAFE");
    report(kind, target, 1);
    send(path, old, 409);
    Browser second = login();
    var tabs = List.of(browser, second);
    var forms = new ArrayList<String>();
    for (var tab : tabs) {
      var html = tab.exchange(path, null, 200);
      forms.add("version=2&operation=" + field(html, "operation") + "&action=DISMISS&reason=SAFE");
    }
    var gate = new CyclicBarrier(2);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var tasks =
          List.of(0, 1).stream()
              .map(
                  i ->
                      pool.submit(
                          () -> {
                            gate.await();
                            tabs.get(i).exchange(path + "/decision", forms.get(i), 0);
                            return tabs.get(i).status;
                          }))
              .toList();
      assertThat(List.of(tasks.getFirst().get(), tasks.getLast().get()))
          .containsExactlyInAnyOrder(303, 409);
    }
    assertThat(count(path, "DISMISS")).isOne();
    assertThat(get(ROOT)).doesNotContain(path);
  }

  @Test
  void auditFailureRollsBackAllWrites() throws Exception {
    String path = report(Kind.PROFILE, mark, 0);
    var hide = form(path, "HIDE", "SPAM");
    failAudit(path, hide);
    assertRolledBack(path);
    assertThat(hidden()).isFalse();
    send(path, hide, 303);
  }

  void failAudit(String path, String hide) throws Exception {
    jdbc.execute(
        "alter table admin_audit add constraint fail_case check (action != 'HIDE' or target_ref != '"
            + number(path)
            + "')");
    try {
      send(path, hide, 500);
    } finally {
      jdbc.execute("alter table admin_audit drop check fail_case");
    }
  }

  void assertRolledBack(String path) throws Exception {
    assertThat(count(path, "HIDE")).isZero();
    var detail = get(path);
    assertThat(detail).contains("미처리 1건", "숨김 확정");
    assertThat(field(detail, "version")).isEqualTo("1");
    assertThat(
            jdbc.queryForObject(
                "select count(*) from moderation_decisions where case_number=uuid_to_bin(?)",
                Integer.class,
                number(path)))
        .isZero();
  }

  @Test
  void changedNicknameAndAutomaticHide() throws Exception {
    String path = report(Kind.PROFILE, mark, 0);
    var hide = form(path, "HIDE", "SPAM");
    jdbc.update("update devices set nickname='changed' where mark=?", mark);
    send(path, hide, 409);
    assertThat(get(path)).doesNotContain("nick&gt;");
    assertThat(get(path + "?open=true")).contains("신고 당시", "&lt;nick&gt;", "changed");
    for (int i = 1; i <= 3; i++) report(Kind.PROFILE, mark, i);
    jdbc.update("update devices set moderation_hidden=true where mark=?", mark);
    assertThat(get(ROOT + "?queue=AUTO")).contains(path, "자동 숨김");
    send(path, form(path, "HIDE", "ABUSE"), 303);
    assertThat(get(ROOT + "?queue=AUTO")).doesNotContain(path);
    assertThat(hidden()).isTrue();
  }

  String post(int n, String parent) {
    jdbc.update(
        "insert into community_posts(device_id,post_number,parent_id,line_id,kind,body,created_at,expires_at) values(uuid_to_bin(?),?,?,'A','murmur','<reply>',?,?)",
        owner.toString(),
        n,
        parent,
        java.time.LocalDateTime.ofInstant(start, java.time.ZoneOffset.UTC),
        java.time.LocalDateTime.ofInstant(start.plusSeconds(100), java.time.ZoneOffset.UTC));
    return jdbc.queryForObject(
        "select id from community_posts where device_id=uuid_to_bin(?) and post_number=?",
        String.class,
        owner.toString(),
        n);
  }

  @Test
  void onlySelectedReplyAndNoExpiredRestore() throws Exception {
    var parent = post(1, null);
    var reply = post(2, parent);
    post(3, parent);
    var path = report(Kind.COMMUNITY, reply, 0);
    assertThat(get(path + "?open=true")).contains("답글", "&lt;reply&gt;");
    var form = form(path, "HIDE", "SPAM");
    browser.measure("cases-reply");
    send(path, form, 303);
    assertThat(
            jdbc.queryForList(
                "select id from community_posts where device_id=uuid_to_bin(?) and moderation_hidden",
                String.class,
                owner.toString()))
        .containsExactly(reply);
    var restore = form(path, "RESTORE", "SAFE");
    clock.set(start.plusSeconds(99));
    reauth(path, "SAFE");
    clock.set(start.plusSeconds(100));
    assertThat(get(path + "?open=true"))
        .contains("공개 종료")
        .doesNotContain("&lt;reply&gt;", "/admin/reauth");
    send(path, restore, 409);
    var missing = report(Kind.COMMUNITY, "999999999", 0);
    assertThat(get(missing)).contains("대상 없음");
    send(missing, form(missing, "CLOSE", "GONE"), 303);
  }

  @Test
  void onlyReportedOpenedFlagPhotoWithAudit() throws Exception {
    jdbc.update(
        "insert into people_flags(author,request_hash,station,title,body,photo_hash,created_at) values(uuid_to_bin(?),random_bytes(32),'S','title','<body>',random_bytes(32),?)",
        owner.toString(),
        start);
    String flag =
        jdbc.queryForObject(
            "select id from people_flags where author=uuid_to_bin(?)",
            String.class,
            owner.toString());
    object = "flags/" + flag + "/" + UUID.randomUUID() + ".jpg";
    objects.put(object, "picture".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    jdbc.update("insert into flag_photos(flag,object_key) values(?,?)", flag, object);
    jdbc.update(
        "insert into flag_receipts(viewer,flag,day,slot,received_at,expires_day,opened_day,hidden,reported_opened) values(uuid_to_bin(?),?,1,'F',1,8,1,true,true)",
        viewers.getFirst().toString(),
        flag);
    String path = report(Kind.FLAG, flag, 0);
    String other = report(Kind.FLAG, "999999999", 0);
    int reads = s3.reads();
    assertThat(get(ROOT)).doesNotContain("<img", "&lt;body&gt;", "private-note");
    assertThat(get(path + "?open=true"))
        .contains("사진 보기", "&lt;body&gt;")
        .doesNotContain(object, "<img");
    String photo = "caseNumber=" + number(path) + "&version=1";
    browser.exchange(other + "/photo", photo, 404);
    browser.exchange(path + "/photo", photo + "&flag=2", 400);
    new Browser(false).exchange(path + "/photo", photo, 403);
    assertThat(s3.reads()).isEqualTo(reads);
    jdbc.execute(
        "alter table admin_audit add constraint fail_view check (action!='VIEW_PHOTO' or target_ref!='"
            + number(path)
            + "')");
    try {
      assertThat(browser.exchange(path + "/photo", photo, 500)).isEmpty();
    } finally {
      jdbc.execute("alter table admin_audit drop check fail_view");
    }
    assertThat(browser.measure("cases-photo").exchange(path + "/photo", photo, 200))
        .isEqualTo("picture");
    assertThat(browser.response.getHeaders().getContentType().toString()).isEqualTo("image/jpeg");
    assertThat(count(path, "VIEW_PHOTO")).isOne();
    jdbc.update("update flag_receipts set reported_opened=false where flag=?", flag);
    browser.exchange(path + "/photo", photo, 404);
    assertThat(count(path, "VIEW_PHOTO")).isOne();
    assertThat(s3.reads()).isEqualTo(reads + 2);
    send(path, form(path, "HIDE", "SPAM"), 303);
    assertThat(
            jdbc.queryForObject(
                "select moderation_hidden from people_flags where id=?", Boolean.class, flag))
        .isTrue();
  }

  @Test
  void sourceFailureAndRequestGuards() throws Exception {
    String path = report(Kind.PROFILE, mark, 0);
    var hide = form(path, "HIDE", "SPAM");
    browser.origin = INTERNAL;
    send(path, hide, 403);
    browser.origin = PUBLIC;
    var csrf = browser.csrf;
    browser.csrf = "";
    send(path, hide, 403);
    browser.csrf = csrf;
    send(path, hide + "&reason=SPAM", 400);
    send(path, hide.replace("HIDE", "CLOSE").replace("SPAM", "GONE"), 409);
    jdbc.execute(
        "alter table devices add constraint fail_source check (moderation_hidden=false or mark!='"
            + mark
            + "')");
    try {
      send(path, hide, 500);
    } finally {
      jdbc.execute("alter table devices drop check fail_source");
    }
    assertThat(count(path, "HIDE")).isZero();
    assertThat(field(get(path), "version")).isEqualTo("1");
    assertThat(hidden()).isFalse();
    send(path, hide, 303);
  }

  @Test
  void archivedEvidenceAndActions() throws Exception {
    long id = cardFixture.publish(start, "<archived>");
    String path = report(Kind.CARD, Long.toString(id), 0);
    String profile = report(Kind.PROFILE, mark, 0);
    object = "cards/" + id + "/back-0.jpg";
    objects.put(object, "archived".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    String front = "cards/" + id + "/front-0.jpg";
    jdbc.update(
        "insert into card_images(card_id,role,position,object_key) values(?,'front',0,?)",
        id,
        front);
    objects.put(front, "front".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    try {
      var live = get(path + "?open=true");
      assertThat(live)
          .contains("name=\"position\" value=\"0\"", "name=\"position\" value=\"1\"")
          .doesNotContain("name=\"position\" value=\"2\"");
      String request = "caseNumber=" + number(path) + "&version=1";
      browser.exchange(path + "/photo", request + "&position=2", 404);
      browser.exchange(path + "/photo", request + "&position=-1", 404);
      assertThat(browser.exchange(path + "/photo", request + "&position=0", 200))
          .isEqualTo("front");
      assertThat(browser.exchange(path + "/photo", request + "&position=1", 200))
          .isEqualTo("archived");
      assertThat(count(path, "VIEW_PHOTO")).isEqualTo(2);
      var stale = form(path, "HIDE", "SPAM");
      for (int i = 1; i < 4; i++) report(Kind.CARD, Long.toString(id), i);
      browser.exchange(path + "/photo", request, 409);
      eraseOwner();
      send(path, stale, 409);
      assertThat(get(path))
          .contains("보관본", "기각 확정", "종결 확정")
          .doesNotContain("복원", "숨김 확정", "archived&gt;");
      String detail = get(path + "?open=true");
      assertThat(detail).contains("&lt;archived&gt;").doesNotContain(object);
      assertThat(count(path, "VIEW_EVIDENCE")).isOne();
      String photo = "caseNumber=" + number(path) + "&version=" + field(detail, "version");
      browser.exchange(path + "/photo", photo + "&position=3", 404);
      assertThat(browser.exchange(path + "/photo", photo + "&position=0", 200)).isEqualTo("front");
      assertThat(browser.exchange(path + "/photo", photo + "&position=1", 200))
          .isEqualTo("archived");
      assertThat(count(path, "VIEW_PHOTO")).isEqualTo(4);
      send(path, form(path, "RESTORE", "SAFE"), 409);
      send(path, form(path, "DISMISS", "SAFE"), 303);
      assertThat(get(path)).doesNotContain("/decision");
      assertThat(get(profile)).contains("보관본").doesNotContain("nick&gt;", mark);
      assertThat(get(profile + "?open=true")).contains("보관본", "nick&gt;").doesNotContain(mark);
      send(profile, form(profile, "CLOSE", "GONE"), 303);
    } finally {
      objects.delete(front);
    }
  }

  private void eraseOwner() {
    UUID token = UUID.randomUUID();
    jdbc.update(
        "update devices set token_hash=unhex(sha2(?,256)) where id=uuid_to_bin(?)",
        token.toString(),
        owner.toString());
    var client = RestClient.create("http://localhost:" + port);
    assertThat(
            client
                .delete()
                .uri("/api/me")
                .headers(h -> h.setBearerAuth(token.toString()))
                .retrieve()
                .toBodilessEntity()
                .getStatusCode()
                .value())
        .isEqualTo(204);
  }

  @Test
  void retainsClosedCasesWithoutRestoringAndReadsNotes() throws Exception {
    long id = cardFixture.publish(start, "closed card");
    String path = report(Kind.CARD, Long.toString(id), 0);
    send(path, form(path, "HIDE", "ABUSE"), 303);
    jdbc.update(
        "insert into notes(device_id,category,body,created_at) values(uuid_to_bin(?),'chat','archived reply',?)",
        owner.toString(),
        start);
    String note =
        report(
            Kind.NOTE,
            jdbc.queryForObject(
                "select id from notes where device_id=uuid_to_bin(?)",
                String.class,
                owner.toString()),
            0);
    eraseOwner();
    assertThat(get(path + "?open=true"))
        .contains("보관본", "closed card")
        .doesNotContain("/decision", "복원");
    assertThat(get(note + "?open=true")).contains("보관본", "archived reply", "기각 확정", "종결 확정");
    send(note, form(note, "CLOSE", "GONE"), 303);
  }
}
