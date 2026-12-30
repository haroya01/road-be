package com.haroya.road.flag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.haroya.road.device.api.Viewer;
import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.client.RestClient;

@IntegrationTest
class FlagDaysTest {
  private static final Instant NOW = Instant.parse("2026-12-31T15:00:00.123Z");
  private static final long DAY = LocalDate.of(2027, 1, 1).toEpochDay();
  private static final String HOME = "s005093";
  private static final String NEXT = "s005096";
  private static final String FAR = "s000375";
  private static final List<Alight> HISTORY =
      List.of(new Alight(HOME, "1e5c54c3fe", UUID.randomUUID().toString(), 1, true));

  @Autowired JdbcTemplate jdbc;
  @Autowired FlagDays days;
  @Autowired FlagRepository flags;
  @Autowired QueryContracts contracts;
  @MockitoSpyBean FlagDayRepository repository;
  private DeviceFixture devices;
  private RestClient client;
  private final List<String> ids = new ArrayList<>();
  private Viewer viewer;
  private Viewer author;
  private String token;

  @BeforeEach
  void setup(@LocalServerPort int port) throws Exception {
    devices = new DeviceFixture(jdbc);
    client = RestClient.builder().baseUrl("http://localhost:" + port).build();
    author = register("planter");
    viewer = register("reader");
  }

  private Viewer register(String name) throws Exception {
    var response = DeviceFixture.issue(jdbc, name);
    token = response.get("token").asString();
    var hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
    devices.track(hash);
    var id = devices.idFor(hash);
    ids.add(id.toString());
    return new Viewer(id, response.get("mark").asString());
  }

  @AfterEach
  void cleanup() {
    for (String id : ids) {
      jdbc.update("delete from flag_receipts where viewer=uuid_to_bin(?)", id);
      jdbc.update("delete from flag_days where viewer=uuid_to_bin(?)", id);
    }
    for (String id : ids) jdbc.update("delete from people_flags where author=uuid_to_bin(?)", id);
    devices.close();
  }

  private int plantedDays;

  private long plant(Viewer writer, String station) {
    var flag =
        new PeopleFlag(
            writer.id(),
            UUID.randomUUID(),
            station,
            "title",
            "body",
            null,
            NOW.minusSeconds(1 + 86400L * plantedDays++));
    flags.insert(flag, null);
    return flag.id();
  }

  private record Receipt(long flag, String slot, long day, long receivedAt, long expires) {}

  private List<Receipt> receipts(Viewer reader) {
    return jdbc.query(
        "select flag,slot,day,received_at,expires_day from flag_receipts where viewer=uuid_to_bin(?) order by day,slot",
        (r, i) ->
            new Receipt(r.getLong(1), r.getString(2), r.getLong(3), r.getLong(4), r.getLong(5)),
        reader.id().toString());
  }

  private void distribute(Instant time) {
    days.distribute(viewer, time, HISTORY);
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1, 2, 3})
  void fillsOnlyMissingSlotsLaterTheSameDay(int size) {
    var stations = List.of(FAR, HOME, NEXT);
    for (String stop : stations.subList(0, size)) plant(author, stop);
    distribute(NOW);
    var first = receipts(viewer);
    assertThat(first)
        .extracting(Receipt::slot)
        .containsExactlyElementsOf(List.of("F", "N1", "N2").subList(0, size));
    for (var receipt : first) {
      assertThat(receipt.day).isEqualTo(DAY);
      assertThat(receipt.receivedAt).isEqualTo(NOW.toEpochMilli());
      assertThat(receipt.expires).isEqualTo(DAY + (receipt.slot.equals("F") ? 30 : 7));
    }
    for (String stop : stations) plant(author, stop);
    distribute(NOW.minusMillis(124));
    assertThat(receipts(viewer)).isEqualTo(first);
    distribute(NOW.plusSeconds(5));
    var filled = receipts(viewer);
    assertThat(filled)
        .containsAll(first)
        .extracting(Receipt::slot)
        .containsExactly("F", "N1", "N2");
    for (String stop : stations) plant(author, stop);
    distribute(NOW.plusSeconds(10));
    assertThat(receipts(viewer)).isEqualTo(filled);
  }

  @Test
  void hiddenOrBlockedFlagsKeepTheirSlots() {
    long hidden = plant(author, HOME);
    distribute(NOW);
    jdbc.update("update flag_receipts set hidden=true where flag=?", hidden);
    jdbc.update("update people_flags set moderation_hidden=true where id=?", hidden);
    plant(author, NEXT);
    plant(author, HOME);
    distribute(NOW.plusSeconds(1));
    distribute(NOW.plusSeconds(2));
    assertThat(receipts(viewer)).extracting(Receipt::slot).containsExactly("N1", "N2");
    assertThat(receipts(viewer)).extracting(Receipt::flag).contains(hidden);
  }

  @Test
  void simultaneousRefillsFillEachSlotOnce() throws Exception {
    distribute(NOW);
    for (String stop : List.of(HOME, NEXT, FAR, HOME, NEXT, FAR)) plant(author, stop);
    var barrier = new CyclicBarrier(2);
    doAnswer(
            call -> {
              barrier.await(10, TimeUnit.SECONDS);
              return call.callRealMethod();
            })
        .when(repository)
        .lockDay(any(), anyLong());
    race(NOW.plusSeconds(1));
    verify(repository, times(2)).lockDay(viewer.id(), DAY);
    assertThat(receipts(viewer)).extracting(Receipt::slot).containsExactly("F", "N1", "N2");
  }

  @Test
  void invalidAndEmptyHistoriesDoNotClaimTheDay() {
    plant(author, HOME);
    days.distribute(viewer, NOW, List.of());
    var invalid = List.of(new Alight(HOME, "bad", UUID.randomUUID().toString(), 1, true));
    days.distribute(viewer, NOW, invalid);
    verify(repository, never()).lastDay(any());
    distribute(NOW);
    assertThat(receipts(viewer)).hasSize(1);
  }

  @Test
  void rollsOverAtTokyoMidnightPerViewer() {
    distribute(NOW.minusMillis(124));
    plant(author, HOME);
    distribute(NOW.minusMillis(123));
    days.distribute(author, NOW, HISTORY);
    assertThat(receipts(viewer)).hasSize(1);
    assertThat(receipts(author)).isEmpty();
  }

  @Test
  void rejectsSelfAndFreshlyBlockedAuthorsAndFillsAfterUnblocking() {
    plant(viewer, HOME);
    plant(author, NEXT);
    var block =
        client
            .put()
            .uri("/api/people/{mark}/block", author.mark())
            .headers(h -> h.setBearerAuth(token));
    block.retrieve().toBodilessEntity();
    try {
      distribute(NOW);
      assertThat(receipts(viewer)).isEmpty();
    } finally {
      client
          .delete()
          .uri("/api/people/{mark}/block", author.mark())
          .headers(h -> h.setBearerAuth(token))
          .retrieve()
          .toBodilessEntity();
    }
    distribute(NOW);
    assertThat(receipts(viewer)).hasSize(1);
  }

  @Test
  void skipsHiddenFlagsBeforeTheStationLimitAndFillsOnRestore() {
    long eligible = plant(author, HOME);
    for (int i = 0; i < 32; i++) plant(author, HOME);
    long distant = plant(author, FAR);
    jdbc.update(
        "update people_flags set moderation_hidden=true where author=uuid_to_bin(?) and id<>?",
        author.id().toString(),
        eligible);
    distribute(NOW);
    assertThat(receipts(viewer)).extracting(Receipt::flag).containsExactly(eligible);
    jdbc.update("update people_flags set moderation_hidden=false where id=?", distant);
    distribute(NOW.plusSeconds(1));
    assertThat(receipts(viewer))
        .extracting(Receipt::flag)
        .containsExactlyInAnyOrder(eligible, distant);
  }

  @Test
  void aHideCommittedAfterSelectionPreventsReceiptCreation() {
    long flag = plant(author, HOME);
    doAnswer(
            call -> {
              var candidates = call.callRealMethod();
              try (var worker = Executors.newSingleThreadExecutor()) {
                worker
                    .submit(
                        () ->
                            jdbc.update(
                                "update people_flags set moderation_hidden=true where id=?", flag))
                    .get(10, TimeUnit.SECONDS);
              }
              return candidates;
            })
        .when(repository)
        .candidates(any());
    distribute(NOW);
    assertThat(receipts(viewer)).isEmpty();
  }

  @Test
  void exclusionsDoNotBuryTheOnlyEligibleFlagAtABusyStation() {
    long eligible = plant(author, HOME);
    for (int i = 0; i < 40; i++) plant(viewer, HOME);
    distribute(NOW);
    assertThat(receipts(viewer)).extracting(Receipt::flag).containsExactly(eligible);
  }

  @Test
  void expiryFreesOnlyUnopenedStationsAndNeverReissuesTheSameFlag() {
    long opened = plant(author, HOME);
    plant(author, NEXT);
    plant(author, FAR);
    distribute(NOW);
    jdbc.update("update flag_receipts set opened_day=?,hidden=true where flag=?", DAY, opened);
    plant(author, HOME);
    long replacement = plant(author, NEXT);
    long distant = plant(author, FAR);
    distribute(NOW.plus(6, ChronoUnit.DAYS));
    assertThat(receipts(viewer)).hasSize(3);
    distribute(NOW.plus(7, ChronoUnit.DAYS));
    assertThat(receipts(viewer)).hasSize(4).last().extracting(Receipt::flag).isEqualTo(replacement);
    distribute(NOW.plus(30, ChronoUnit.DAYS));
    assertThat(receipts(viewer)).hasSize(5).last().extracting(Receipt::flag).isEqualTo(distant);
  }

  @Test
  void retriesOnlyTheFirstDayCollisionAndSerializesLaterUpdates() throws Exception {
    plant(author, HOME);
    var barrier = new CyclicBarrier(2);
    Answer<Object> simultaneous =
        call -> {
          barrier.await(10, TimeUnit.SECONDS);
          return call.callRealMethod();
        };
    doAnswer(simultaneous).when(repository).insertDay(any(), anyLong());
    doAnswer(simultaneous).when(repository).advance(any(), anyLong());
    race(NOW);
    verify(repository, times(3)).lastDay(viewer.id());
    assertThat(receipts(viewer)).hasSize(1);
    plant(author, NEXT);
    race(NOW.plus(1, ChronoUnit.DAYS));
    verify(repository, times(2)).advance(viewer.id(), DAY + 1);
    assertThat(receipts(viewer)).hasSize(2);
  }

  private void race(Instant now) throws Exception {
    try (var pool = Executors.newFixedThreadPool(2)) {
      var start = new CyclicBarrier(2);
      Callable<Void> work =
          () -> {
            start.await(10, TimeUnit.SECONDS);
            distribute(now);
            return null;
          };
      var a = pool.submit(work);
      var b = pool.submit(work);
      a.get(20, TimeUnit.SECONDS);
      b.get(20, TimeUnit.SECONDS);
    }
  }

  @Test
  void independentViewersCanReceiveTheSameFlag() throws Exception {
    var other = register("another");
    long id = plant(author, HOME);
    distribute(NOW);
    days.distribute(other, NOW, HISTORY);
    assertThat(receipts(viewer)).extracting(Receipt::flag).containsExactly(id);
    assertThat(receipts(other)).isEqualTo(receipts(viewer));
  }

  @Test
  void receiptFailureRollsBackDayAndDoesNotRetry() {
    long id = plant(author, HOME);
    jdbc.update(
        "insert into flag_receipts(viewer,flag,day,slot,received_at,expires_day) values(uuid_to_bin(?),?,?,'N1',?,?)",
        viewer.id().toString(),
        plant(author, FAR),
        DAY,
        NOW.toEpochMilli(),
        DAY + 30);
    assertThatThrownBy(() -> distribute(NOW)).isInstanceOf(DataIntegrityViolationException.class);
    verify(repository).lastDay(viewer.id());
    jdbc.update("delete from flag_receipts where viewer=uuid_to_bin(?)", viewer.id().toString());
    distribute(NOW);
    assertThat(receipts(viewer)).extracting(Receipt::flag).contains(id);
  }

  @Test
  void skewedStationStillLeavesRoomForOtherStations() throws Exception {
    jdbc.update(
        """
      insert into people_flags(author,request_hash,station,title,body,created_at)
      with recursive n(i) as (select 1 union all select i+1 from n where i<100)
      select uuid_to_bin(?),unhex(sha2(uuid(),256)),?,'a','b',utc_timestamp() from n cross join n m
      """,
        author.id().toString(),
        HOME);
    long nearby = plant(author, NEXT);
    long far = plant(author, FAR);
    jdbc.execute("analyze table people_flags");
    var measured =
        contracts.capture(
            "flag-days-full",
            () -> {
              distribute(NOW);
              return null;
            });
    contracts.capture(
        "flag-days-repeat",
        () -> {
          distribute(NOW.plusMillis(1));
          return null;
        });
    String sql = measured.queries().get(5).sql();
    var id = viewer.id();
    var binary =
        ByteBuffer.allocate(16)
            .putLong(id.getMostSignificantBits())
            .putLong(id.getLeastSignificantBits())
            .array();
    String plan = jdbc.queryForObject("explain analyze " + sql, String.class, binary);
    assertThat(plan)
        .contains(
            "skip scan for deduplication",
            "Index lookup on pf2_0 using people_flags_station",
            "rows=34 loops=1",
            "rows=11.3 loops=3")
        .doesNotContain("Table scan on pf", "Index scan on pf");
    assertThat(receipts(viewer)).hasSize(3).extracting(Receipt::flag).contains(nearby, far);
  }
}
