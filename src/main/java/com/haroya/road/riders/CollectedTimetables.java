package com.haroya.road.riders;

import com.haroya.road.riders.Folds.Side;
import com.haroya.road.riders.api.Timetables;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class CollectedTimetables implements Timetables {
  private static final List<String> DAYS = List.of("weekday", "saturday", "holiday");
  private static final int FIX_MINUTES = 10;
  private final EntityManager em;
  private final Folds folds;
  private final Surveys surveys;
  private final Lines lines;
  private final OpenTimetables opened;

  CollectedTimetables(
      EntityManager em, Folds folds, Surveys surveys, Lines lines, OpenTimetables opened) {
    this.opened = opened;
    this.em = em;
    this.folds = folds;
    this.surveys = surveys;
    this.lines = lines;
  }

  private record Seen(String line, long pieces, LocalDate last) {}

  private record Ridden(String line, long rides, long undecided, LocalDate last) {}

  private record Count(String station, long total) {}

  @Override
  public int neededDays() {
    return Merge.DAYS;
  }

  @Override
  public List<Line> lines() {
    var found = new HashMap<String, Line>();
    var open = opened.lines();
    for (var row : seen("select t.id.line, sum(t.seen), max(t.id.serviceDay) from ObservedTime t"))
      found.put(row.line, line(row.line, row.pieces, 0, 0, row.last, true, open));
    for (var row : seen("select t.id.line, sum(t.days), max(t.id.month) from ObservedMinute t"))
      found.merge(
          row.line,
          line(row.line, row.pieces, 0, 0, row.last, false, open),
          CollectedTimetables::joined);
    for (var row :
        em.createQuery(
                """
        select r.line, count(r), count(case when r.dayKind is null then 1 end), max(r.serviceDay)
        from SurveyRide r group by r.line
        """,
                Ridden.class)
            .getResultList())
      found.merge(
          row.line,
          line(row.line, 0, row.rides, row.undecided, row.last, true, open),
          CollectedTimetables::joined);
    return found.values().stream()
        .sorted(Comparator.comparing(Line::last).reversed().thenComparing(Line::id))
        .toList();
  }

  private List<Seen> seen(String query) {
    return em.createQuery(query + " group by t.id.line", Seen.class).getResultList();
  }

  private Line line(
      String id,
      long pieces,
      long rides,
      long undecided,
      LocalDate last,
      boolean dated,
      Set<String> open) {
    return new Line(
        id,
        lines.owner(id),
        lines.name(id),
        pieces,
        rides,
        undecided,
        last,
        dated,
        open.contains(id));
  }

  private static Line joined(Line a, Line b) {
    var later = a.last().isAfter(b.last()) || (a.last().equals(b.last()) && a.dated()) ? a : b;
    return new Line(
        a.id(),
        a.owner(),
        a.name(),
        a.pieces() + b.pieces(),
        a.rides() + b.rides(),
        a.undecided() + b.undecided(),
        later.last(),
        later.dated(),
        a.open());
  }

  @Override
  public List<Stop> stops(String line) {
    var collected =
        counts(
            "select t.id.station, sum(t.seen) from ObservedTime t where t.id.line=:line group by t.id.station",
            line);
    counts(
            "select m.id.station, sum(m.days) from ObservedMinute m where m.id.line=:line group by m.id.station",
            line)
        .forEach((station, days) -> collected.merge(station, days, Long::sum));
    var surveyed =
        counts(
            """
            select s.station, count(s) from SurveyStop s
            join SurveyRide r on r.id.device=s.id.device and r.id.ride=s.id.ride
            where r.line=:line and s.stopped=true and s.departed is not null and s.toward is not null
            group by s.station
            """,
            line);
    var stations = new TreeMap<String, Stop>();
    for (var id : collected.keySet()) stations.put(id, stop(id, collected, surveyed));
    for (var id : surveyed.keySet()) stations.put(id, stop(id, collected, surveyed));
    return List.copyOf(stations.values());
  }

  private Map<String, Long> counts(String query, String line) {
    var counts = new HashMap<String, Long>();
    for (var row : em.createQuery(query, Count.class).setParameter("line", line).getResultList())
      counts.put(row.station, row.total);
    return counts;
  }

  private Stop stop(String id, Map<String, Long> collected, Map<String, Long> surveyed) {
    return new Stop(
        id, lines.station(id), collected.getOrDefault(id, 0L), surveyed.getOrDefault(id, 0L));
  }

  @Override
  public List<Direction> directions(String line, String station) {
    var order =
        Comparator.comparing(Side::toward)
            .thenComparing((Side side) -> DAYS.indexOf(side.dayKind()));
    var tables = folds.tables(line, station, order);
    var surveyed = new TreeMap<Side, List<Surveyed>>(order);
    var edits = opened.edits(line, station);
    for (var direction : SurveyTable.directions(surveys.departures(line, station)))
      surveyed.put(
          new Side(direction.toward(), direction.day()),
          SurveyTable.edited(direction, edits).stream().map(this::surveyed).toList());
    var keys = new java.util.TreeSet<>(order);
    keys.addAll(tables.keySet());
    keys.addAll(surveyed.keySet());
    return keys.stream()
        .map(
            key -> {
              var table = tables.getOrDefault(key, Merge.EMPTY);
              return new Direction(
                  lines.station(key.toward()),
                  key.toward(),
                  key.dayKind(),
                  table.days(),
                  table.bands().stream()
                      .map(b -> new Band(b.band(), b.state(), b.perHour()))
                      .toList(),
                  table.departures().stream()
                      .map(d -> new Departure(d.minute(), d.days(), d.grade()))
                      .toList(),
                  surveyed.getOrDefault(key, List.of()));
            })
        .toList();
  }

  private Surveyed surveyed(SurveyTable.Edited edited) {
    var seen = edited.seen();
    var edit = edited.edit();
    String grade = seen.grade() == null ? "" : seen.grade();
    return new Surveyed(
        seen.minute(),
        seen.days(),
        seen.grade(),
        edited.minute(),
        edited.hidden(),
        edit != null,
        edit == null ? seen.minute() : edit.minute(),
        edit == null ? grade : edit.grade());
  }

  @Override
  @Transactional
  public boolean open(String line) {
    return opened.open(line);
  }

  @Override
  @Transactional
  public boolean close(String line) {
    return opened.close(line);
  }

  @Override
  @Transactional
  public boolean hide(Edit edit) {
    return opened.put(place(edit), edit(edit, null));
  }

  @Override
  @Transactional
  public boolean fix(Edit edit, int minute) {
    if (minute < SurveyTable.START
        || minute >= SurveyTable.END
        || Math.abs(minute - edit.minute()) > FIX_MINUTES) throw new IllegalArgumentException();
    return opened.put(place(edit), edit(edit, minute));
  }

  @Override
  @Transactional
  public boolean undo(Edit edit) {
    return opened.drop(place(edit), edit(edit, null));
  }

  private static OpenTimetables.Place place(Edit edit) {
    return new OpenTimetables.Place(edit.line(), edit.station());
  }

  private static SurveyTable.Edit edit(Edit edit, @Nullable Integer fixed) {
    return new SurveyTable.Edit(edit.toward(), edit.day(), edit.minute(), edit.grade(), fixed);
  }
}
