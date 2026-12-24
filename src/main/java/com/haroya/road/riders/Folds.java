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

  private record Place(String station, String toward, String dayKind) {}

  private record MinuteRow(String toward, String dayKind, int minute, String grade, long days) {}

  private record TallyRow(
      String toward, String dayKind, String measure, String band, int amount, long seen) {}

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
  TreeMap<Side, Merge.Table> tables(String line, String station, Comparator<Side> order) {
    var sides = new TreeMap<Side, Folded>(order);
    for (var row :
        em.createQuery(
                """
        select m.id.toward, m.id.dayKind, m.id.minute, m.id.grade, sum(m.days)
        from ObservedMinute m where m.id.line = :line and m.id.station = :station
        group by m.id.toward, m.id.dayKind, m.id.minute, m.id.grade
        """,
                MinuteRow.class)
            .setParameter("line", line)
            .setParameter("station", station)
            .getResultList())
      sides
          .computeIfAbsent(new Side(row.toward, row.dayKind), k -> new Folded())
          .add(new Merge.Seen(row.minute, row.grade, (int) row.days));
    for (var row :
        em.createQuery(
                """
        select t.id.toward, t.id.dayKind, t.id.measure, t.id.band, t.id.amount, sum(t.seen)
        from ObservedTally t where t.id.line = :line and t.id.station = :station
        group by t.id.toward, t.id.dayKind, t.id.measure, t.id.band, t.id.amount
        """,
                TallyRow.class)
            .setParameter("line", line)
            .setParameter("station", station)
            .getResultList())
      sides
          .computeIfAbsent(new Side(row.toward, row.dayKind), k -> new Folded())
          .add(new Tally(row.measure, row.band, row.amount), (int) row.seen);
    var tables = new TreeMap<Side, Merge.Table>(order);
    sides.forEach((side, folded) -> tables.put(side, Merge.table(folded)));
    return tables;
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
