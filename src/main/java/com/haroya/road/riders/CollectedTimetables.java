package com.haroya.road.riders;

import com.haroya.road.riders.Merge.Sighting;
import com.haroya.road.riders.api.Timetables;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class CollectedTimetables implements Timetables {
  private static final List<String> DAYS = List.of("weekday", "saturday", "holiday");
  private final EntityManager em;
  private final Pieces pieces;
  private final Surveys surveys;
  private final Lines lines;

  CollectedTimetables(EntityManager em, Pieces pieces, Surveys surveys, Lines lines) {
    this.em = em;
    this.pieces = pieces;
    this.surveys = surveys;
    this.lines = lines;
  }

  private record Seen(String line, long pieces, LocalDate last) {}

  private record Ridden(String line, long rides, long undecided, LocalDate last) {}

  private record Count(String station, long total) {}

  private record Key(String toward, String day) {}

  @Override
  public int neededDays() {
    return Merge.DAYS;
  }

  @Override
  public List<Line> lines() {
    var found = new HashMap<String, Line>();
    for (var row :
        em.createQuery(
                """
        select t.id.line, sum(t.seen), max(t.id.serviceDay) from ObservedTime t group by t.id.line
        """,
                Seen.class)
            .getResultList()) found.put(row.line, line(row.line, row.pieces, 0, 0, row.last));
    for (var row :
        em.createQuery(
                """
        select r.line, count(r), count(case when r.dayKind is null then 1 end), max(r.serviceDay)
        from SurveyRide r group by r.line
        """,
                Ridden.class)
            .getResultList()) {
      var seen = found.get(row.line);
      var last = seen == null || seen.last().isBefore(row.last) ? row.last : seen.last();
      found.put(
          row.line,
          line(row.line, seen == null ? 0 : seen.pieces(), row.rides, row.undecided, last));
    }
    return found.values().stream()
        .sorted(Comparator.comparing(Line::last).reversed().thenComparing(Line::id))
        .toList();
  }

  private Line line(String id, long pieces, long rides, long undecided, LocalDate last) {
    return new Line(id, lines.owner(id), lines.name(id), pieces, rides, undecided, last);
  }

  @Override
  public List<Stop> stops(String line) {
    var collected =
        counts(
            "select t.id.station, sum(t.seen) from ObservedTime t where t.id.line=:line group by t.id.station",
            line);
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
    var order = Comparator.comparing(Key::toward).thenComparing((Key key) -> DAYS.indexOf(key.day));
    var sightings = new TreeMap<Key, List<Sighting>>(order);
    for (var seen : pieces.times(line, station))
      sightings
          .computeIfAbsent(new Key(seen.toward(), seen.dayKind()), k -> new ArrayList<>())
          .add(seen.sighting());
    var surveyed = new TreeMap<Key, List<Departure>>(order);
    for (var direction : SurveyController.directions(surveys.departures(line, station)))
      surveyed.put(
          new Key(direction.toward(), direction.day()),
          direction.departures().stream()
              .map(d -> new Departure(d.minute(), d.days(), d.grade()))
              .toList());
    var keys = new java.util.TreeSet<>(order);
    keys.addAll(sightings.keySet());
    keys.addAll(surveyed.keySet());
    return keys.stream()
        .map(
            key -> {
              var table = Merge.table(sightings.getOrDefault(key, List.of()));
              return new Direction(
                  lines.station(key.toward),
                  key.day,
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
}
