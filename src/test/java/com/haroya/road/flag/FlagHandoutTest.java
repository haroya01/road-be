package com.haroya.road.flag;

import static com.haroya.road.flag.FlagHandout.Slot.F;
import static com.haroya.road.flag.FlagHandout.Slot.N1;
import static com.haroya.road.flag.FlagHandout.Slot.N2;
import static com.haroya.road.flag.FlagHandout.dayOf;
import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.flag.FlagHandout.Candidate;
import com.haroya.road.flag.FlagHandout.Pick;
import com.haroya.road.flag.FlagHandout.Recipient;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FlagHandoutTest {
  private static final Instant MIDNIGHT = Instant.parse("2026-12-31T15:00:00Z");
  private static final long DAY = LocalDate.of(2027, 1, 1).toEpochDay();
  private static final UUID VIEWER = new UUID(1, 2);
  private static final UUID AUTHOR = new UUID(3, 4);
  private static final UUID BLOCKED = new UUID(5, 6);
  private static final Recipient READER = new Recipient(VIEWER, Set.of(), Set.of(), Set.of());
  private static final String RIDE = "4f67495c-64fa-4183-9e2f-079007eb2bf5";
  private static final List<Alight> HOME = List.of(alight("home", 1));

  private static Alight alight(String id, long time) {
    return new Alight(id, "line", RIDE, time, true);
  }

  private static Candidate flag(long id, String station) {
    return new Candidate(id, station, AUTHOR);
  }

  private static Station east(double meters) {
    return new Station("stop", 0, meters / 6_378_137, Set.of("line"));
  }

  private static FlagHandout rules(Map<String, Station> stops) {
    var stations = new HashMap<>(stops);
    stations.put("home", east(0));
    return new FlagHandout(stations);
  }

  @ParameterizedTest
  @CsvSource({"29999.99, N1", "30000, N1", "30000.01, F"})
  void includesThirtyKmInNearRange(double meters, FlagHandout.Slot slot) {
    var handout = rules(Map.of("edge", east(meters)));
    var picks = handout.pick(DAY, READER, HOME, List.of(flag(1, "edge")), Map.of());
    assertThat(picks).extracting(Pick::slot).containsExactly(slot);
  }

  @Test
  void expiresOnTokyoCalendarDaysFromMidnight() {
    var handout = rules(Map.of("away", east(50000)));
    var flags = List.of(flag(1, "home"), flag(2, "away"));
    assertThat(handout.pick(dayOf(MIDNIGHT.minusMillis(1)), READER, HOME, flags, Map.of()))
        .containsExactly(new Pick(1, N1, DAY + 6), new Pick(2, F, DAY + 29));
    assertThat(handout.pick(dayOf(MIDNIGHT), READER, HOME, flags, Map.of()))
        .containsExactly(new Pick(1, N1, DAY + 7), new Pick(2, F, DAY + 30));
  }

  @Test
  void emptyHistoryOrEmptyPoolGivesNothing() {
    var handout = rules(Map.of());
    assertThat(handout.pick(DAY, READER, HOME, List.of(), Map.of())).isEmpty();
    assertThat(handout.accepted(MIDNIGHT, List.of())).isEmpty();
  }

  @Test
  void validatesWholeHistoryBeforeLimitingOrigins() {
    var handout = rules(Map.of());
    var history = new ArrayList<>(Collections.nCopies(100, alight("home", 2)));
    var accepted = handout.accepted(MIDNIGHT, history);
    assertThat(accepted).hasSize(100);
    assertThat(handout.pick(DAY, READER, accepted, List.of(flag(1, "home")), Map.of())).hasSize(1);
    history.set(99, alight("missing", 1));
    assertThat(handout.accepted(MIDNIGHT, history)).isEqualTo(history.subList(0, 99));
  }

  @Test
  void existingNearSlotKeepsItsStationAndSpreadsTheRemainingPicks() {
    var handout = rules(Map.of("next", east(100), "west", east(-20000), "far", east(50000)));
    var reader = new Recipient(VIEWER, Set.of(), Set.of(), Set.of("home"));
    var flags = List.of(flag(1, "home"), flag(2, "next"), flag(3, "west"), flag(4, "far"));
    var taken = Map.of(N1, "home");
    assertThat(handout.pick(DAY, reader, HOME, flags, taken))
        .containsExactly(new Pick(3, N2, DAY + 7), new Pick(4, F, DAY + 30));
  }

  @Test
  void aSingleVacancyDoesNotRedistributeTheOccupiedStations() {
    var handout = rules(Map.of("west", east(-20000), "far", east(50000)));
    var reader = new Recipient(VIEWER, Set.of(), Set.of(), Set.of("home", "west"));
    var flags = List.of(flag(1, "home"), flag(2, "west"), flag(3, "far"));
    var taken = Map.of(N1, "home", N2, "west");
    assertThat(handout.pick(DAY, reader, HOME, flags, taken))
        .containsExactly(new Pick(3, F, DAY + 30));
    assertThat(handout.pick(DAY, reader, HOME, flags.subList(0, 2), taken)).isEmpty();
  }

  @Test
  void usesLatestTenDistinctIdsEvenWithIdenticalCoordinates() {
    var stations = new HashMap<String, Station>();
    var history = new ArrayList<Alight>();
    for (int i = 1; i <= 11; i++) {
      stations.put("s" + i, east(Math.min(i, 3) * 100000));
      history.add(alight("s" + i, i));
    }
    history.add(alight("s11", 12));
    history.add(alight("missing", 14));
    history.add(new Alight("s1", "wrong", RIDE, 15, true));
    var flags = List.of(flag(1, "s1"), flag(2, "s2"));
    var handout = rules(stations);
    var accepted = handout.accepted(MIDNIGHT, history);
    assertThat(handout.pick(DAY, READER, accepted, flags, Map.of()))
        .containsExactly(new Pick(2, N1, DAY + 7), new Pick(1, F, DAY + 30));
  }

  @Test
  void islandHistoryFillsNearSlotsWithDistantStations() throws IOException {
    var handout = new FlagHandout(Station.load());
    var island = List.of(new Alight("miyajima-pier", "jr-miyajima", RIDE, 1, true));
    var distant = List.of(flag(1, "s005093"), flag(2, "s000375"));
    assertThat(handout.pick(DAY, READER, island, distant, Map.of()))
        .hasSize(2)
        .allMatch(pick -> pick.expiresDay() == DAY + 30)
        .extracting(Pick::slot)
        .containsExactly(F, N1);
    assertThat(handout.pick(DAY, READER, island, List.of(flag(3, "miyajimaguchi-pier")), Map.of()))
        .containsExactly(new Pick(3, N1, DAY + 7));
  }

  @Test
  void nearOnlySpreadsAcrossNeighborhoodsBeforeFillingFarSlot() {
    var handout = rules(Map.of("next", east(100), "west", east(-20000), "west2", east(-20100)));
    var flags = List.of(flag(1, "home"), flag(2, "next"), flag(3, "west"), flag(4, "west2"));
    var picks = handout.pick(DAY, READER, HOME, flags, Map.of());
    assertThat(picks).extracting(Pick::slot).containsExactly(N1, N2, F);
    assertThat(picks.subList(0, 2))
        .extracting(p -> p.flagId() <= 2)
        .containsExactlyInAnyOrder(true, false);
    assertThat(picks).extracting(Pick::expiresDay).containsOnly(DAY + 7);
  }

  @Test
  void matchingDistancesFillTheirOwnSlotsBeforeAnySubstitute() {
    var handout = rules(Map.of("far", east(100000), "farther", east(200000)));
    var flags = List.of(flag(1, "home"), flag(2, "far"), flag(3, "farther"));
    var picks = handout.pick(DAY, READER, HOME, flags, Map.of());
    assertThat(picks).extracting(Pick::slot).containsExactly(N1, F, N2);
    assertThat(picks.getFirst()).isEqualTo(new Pick(1, N1, DAY + 7));
    assertThat(picks.subList(1, 3)).extracting(Pick::expiresDay).containsOnly(DAY + 30);
  }

  @Test
  void farSlotMaximizesMinimumDistanceToBothNearPicks() {
    var handout =
        rules(
            Map.of(
                "west",
                east(-29000),
                "east",
                east(29000),
                "left",
                east(-55000),
                "right",
                east(55000),
                "north",
                new Station("north", 0.0063, 0, Set.of("line"))));
    var flags =
        List.of(
            flag(1, "west"), flag(2, "east"), flag(3, "left"), flag(4, "right"), flag(5, "north"));
    assertThat(handout.pick(DAY, READER, HOME, flags, Map.of()))
        .hasSize(3)
        .endsWith(new Pick(5, F, DAY + 30));
  }

  @Test
  void excludesBeforeDeduplicationAndSkipsUnknownStations() {
    var handout = rules(Map.of("active", east(100000), "opened", east(200000), "other", east(10)));
    var reader = new Recipient(VIEWER, Set.of(BLOCKED), Set.of(3L), Set.of("active", "opened"));
    var flags =
        List.of(
            new Candidate(1, "home", VIEWER),
            new Candidate(2, "other", BLOCKED),
            flag(3, "other"),
            flag(4, "active"),
            flag(5, "opened"),
            flag(6, "gone"));
    assertThat(handout.pick(DAY, reader, HOME, flags, Map.of())).isEmpty();
    var more = new ArrayList<>(flags);
    more.add(flag(7, "other"));
    more.add(flag(8, "other"));
    var picks = handout.pick(DAY, reader, HOME, more, Map.of());
    assertThat(picks).hasSize(1);
    assertThat(picks.getFirst().flagId()).isIn(7L, 8L);
  }

  @Test
  void differentStationIdsCanShareCoordinatesAndStillFillBothSlots() {
    var handout = rules(Map.of("another", east(0)));
    var flags = List.of(flag(1, "home"), flag(2, "another"));
    var picks = handout.pick(DAY, READER, HOME, flags, Map.of());
    assertThat(picks).extracting(Pick::flagId).containsExactlyInAnyOrder(1L, 2L);
    assertThat(picks).extracting(Pick::slot).containsExactly(N1, N2);
  }

  @Test
  void stationWinnerIsStableWithinDeviceDayRegardlessOfPoolOrder() {
    var handout = rules(Map.of());
    var flags = LongStream.rangeClosed(1, 100).mapToObj(i -> flag(i, "home")).toList();
    var today = handout.pick(DAY, READER, HOME, flags, Map.of());
    assertThat(today).hasSize(1);
    assertThat(handout.pick(DAY, READER, HOME, flags, Map.of())).isEqualTo(today);
    assertThat(
            handout.pick(
                dayOf(MIDNIGHT.plusSeconds(86399)), READER, HOME, flags.reversed(), Map.of()))
        .isEqualTo(today);
    var another = new Recipient(new UUID(9, 2), Set.of(), Set.of(), Set.of());
    long id = today.getFirst().flagId();
    assertThat(handout.pick(DAY, another, HOME, flags, Map.of()).getFirst().flagId())
        .isNotEqualTo(id);
    assertThat(
            handout
                .pick(dayOf(MIDNIGHT.plusSeconds(86400)), READER, HOME, flags, Map.of())
                .getFirst()
                .flagId())
        .isNotEqualTo(id);
  }
}
