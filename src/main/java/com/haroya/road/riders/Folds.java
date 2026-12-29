package com.haroya.road.riders;

import com.haroya.road.riders.Merge.Folded;
import com.haroya.road.riders.Merge.Sighting;
import com.haroya.road.riders.Merge.Tally;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class Folds {
  private static final int FOLD_AFTER_DAYS = 6;
  private static final int MONTHS_KEPT = 4;
  private static final Duration DAY_STARTS = Duration.ofHours(3);
  private final EntityManager em;
  private final Clock clock;

  Folds(EntityManager em, Clock clock) {
    this.em = em;
    this.clock = clock;
  }

  record Batch(LocalDate day, String line) {}

  record Side(String toward, String dayKind) {}

  record Stop(String station, Side side) {}

  private record Place(String station, String toward, String dayKind) {}

  private record MinuteRow(
      String station, String toward, String dayKind, int minute, String grade, long days) {}

  private record TallyRow(
      String station,
      String toward,
      String dayKind,
      String measure,
      String band,
      int amount,
      long seen) {}

  @Transactional(readOnly = true)
  List<Batch> due() {
    var serviceDay = LocalDate.ofInstant(clock.instant().minus(DAY_STARTS), Tickets.TOKYO);
    return em.createQuery(
            """
        select distinct t.id.serviceDay, t.id.line from ObservedTime t
        where t.id.serviceDay <= :day order by t.id.serviceDay, t.id.line
        """,
            Batch.class)
        .setParameter("day", serviceDay.minusDays(FOLD_AFTER_DAYS))
        .getResultList();
  }

  @Transactional
  void fold(Batch batch) {
    var rows =
        em.createQuery(
                "select t from ObservedTime t where t.id.serviceDay = :day and t.id.line = :line",
                ObservedTime.class)
            .setParameter("day", batch.day)
            .setParameter("line", batch.line)
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getResultList();
    var month = batch.day.withDayOfMonth(1);
    var places = new HashMap<Place, List<Sighting>>();
    for (var row : rows) {
      var id = row.id();
      places
          .computeIfAbsent(
              new Place(id.station(), id.toward(), id.dayKind()), k -> new ArrayList<>())
          .add(new Sighting(id.minute(), id.grade(), id.basis().equals("rider")));
    }
    places.forEach(
        (place, sightings) -> {
          var day = Merge.day(sightings);
          day.trains().forEach(train -> add(batch.line, place, month, train));
          day.tallies().forEach((tally, count) -> add(batch.line, place, month, tally, count));
        });
    int deleted =
        em.createQuery(
                "delete from ObservedTime t where t.id.serviceDay = :day and t.id.line = :line")
            .setParameter("day", batch.day)
            .setParameter("line", batch.line)
            .executeUpdate();
    if (deleted != rows.size()) throw new IllegalStateException();
  }

  private void add(String line, Place place, LocalDate month, Sighting train) {
    em.createQuery(
            """
        insert into ObservedMinute
          (id.line, id.station, id.dayKind, id.toward, id.month, id.minute, id.grade, id.basis, days)
        values (:line, :station, :kind, :toward, :month, :minute, :grade, :basis, 1)
        on conflict do update set days = days + 1
        """)
        .setParameter("line", line)
        .setParameter("station", place.station)
        .setParameter("kind", place.dayKind)
        .setParameter("toward", place.toward)
        .setParameter("month", month)
        .setParameter("minute", train.minute())
        .setParameter("grade", train.grade())
        .setParameter("basis", train.grade().isEmpty() ? "" : train.chosen() ? "rider" : "pattern")
        .executeUpdate();
  }

  private void add(String line, Place place, LocalDate month, Tally tally, int count) {
    em.createQuery(
            """
        insert into ObservedTally
          (id.line, id.station, id.dayKind, id.toward, id.month, id.measure, id.band, id.amount, seen)
        values (:line, :station, :kind, :toward, :month, :measure, :band, :amount, :seen)
        on conflict do update set seen = seen + excluded.seen
        """)
        .setParameter("line", line)
        .setParameter("station", place.station)
        .setParameter("kind", place.dayKind)
        .setParameter("toward", place.toward)
        .setParameter("month", month)
        .setParameter("measure", tally.measure())
        .setParameter("band", tally.band())
        .setParameter("amount", tally.amount())
        .setParameter("seen", count)
        .executeUpdate();
  }

  @Transactional(readOnly = true)
  SortedMap<Side, Merge.Table> tables(String line, String station, Comparator<Side> order) {
    var tables = new TreeMap<Side, Merge.Table>(order);
    tables(" and x.id.station = :station", Map.of("line", line, "station", station))
        .forEach((stop, table) -> tables.put(stop.side, table));
    return tables;
  }

  @Transactional(readOnly = true)
  Map<Stop, Merge.Table> tables(String line) {
    return tables("", Map.of("line", line));
  }

  private Map<Stop, Merge.Table> tables(String where, Map<String, String> of) {
    var stops = new HashMap<Stop, Folded>();
    var minutes =
        em.createQuery(
            """
        select x.id.station, x.id.toward, x.id.dayKind, x.id.minute, x.id.grade, sum(x.days)
        from ObservedMinute x where x.id.line = :line"""
                + where
                + " group by x.id.station, x.id.toward, x.id.dayKind, x.id.minute, x.id.grade",
            MinuteRow.class);
    of.forEach(minutes::setParameter);
    for (var row : minutes.getResultList())
      stops
          .computeIfAbsent(stop(row.station, row.toward, row.dayKind), k -> new Folded())
          .add(new Merge.Seen(row.minute, row.grade, (int) row.days));
    var tallies =
        em.createQuery(
            """
        select x.id.station, x.id.toward, x.id.dayKind, x.id.measure, x.id.band, x.id.amount, sum(x.seen)
        from ObservedTally x where x.id.line = :line"""
                + where
                + " group by x.id.station, x.id.toward, x.id.dayKind, x.id.measure, x.id.band, x.id.amount",
            TallyRow.class);
    of.forEach(tallies::setParameter);
    for (var row : tallies.getResultList())
      stops
          .computeIfAbsent(stop(row.station, row.toward, row.dayKind), k -> new Folded())
          .add(new Tally(row.measure, row.band, row.amount), (int) row.seen);
    var tables = new HashMap<Stop, Merge.Table>();
    stops.forEach((stop, folded) -> tables.put(stop, Merge.table(folded)));
    return tables;
  }

  private static Stop stop(String station, String toward, String dayKind) {
    return new Stop(station, new Side(toward, dayKind));
  }

  @Transactional
  void forget() {
    var month = LocalDate.ofInstant(clock.instant(), Tickets.TOKYO).withDayOfMonth(1);
    em.createQuery("delete from ObservedMinute m where m.id.month < :kept")
        .setParameter("kept", month.minusMonths(MONTHS_KEPT))
        .executeUpdate();
    em.createQuery(
            """
        select m from ObservedMinute m
        where m.days = 1 and m.id.month < :last and not exists (
          select 1 from ObservedMinute o
          where o.id.line = m.id.line and o.id.station = m.id.station
            and o.id.dayKind = m.id.dayKind and o.id.toward = m.id.toward
            and o.id.month = m.id.month and o.id.minute = m.id.minute
            and (o.id.grade <> m.id.grade or o.id.basis <> m.id.basis))
        """,
            ObservedMinute.class)
        .setParameter("last", month.minusMonths(1))
        .getResultList()
        .forEach(em::remove);
    em.createQuery("delete from ObservedTally t where t.id.month < :kept")
        .setParameter("kept", month.minusMonths(MONTHS_KEPT))
        .executeUpdate();
  }
}
