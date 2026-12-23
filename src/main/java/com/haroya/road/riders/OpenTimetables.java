package com.haroya.road.riders;

import com.haroya.road.riders.SurveyTable.Direction;
import com.haroya.road.riders.SurveyTable.Edit;
import com.haroya.road.riders.Surveys.Left;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class OpenTimetables {
  private final EntityManager em;
  private final Surveys surveys;
  private final Clock clock;

  OpenTimetables(EntityManager em, Surveys surveys, Clock clock) {
    this.em = em;
    this.surveys = surveys;
    this.clock = clock;
  }

  record Place(String line, String station) {}

  record Board(Place place, List<Direction> directions) {}

  private record Row(
      String line,
      String station,
      String toward,
      String dayKind,
      LocalDate day,
      int minute,
      String grade,
      String basis) {}

  @Transactional(readOnly = true)
  Set<String> lines() {
    return Set.copyOf(
        em.createQuery("select o.line from OpenLine o", String.class).getResultList());
  }

  @Transactional(readOnly = true)
  List<Direction> shown(String line, String station) {
    if (em.find(OpenLine.class, line) == null) return List.of();
    var seen = surveys.departures(line, station);
    return seen.isEmpty() ? List.of() : SurveyTable.shown(seen, edits(line, station));
  }

  @Transactional(readOnly = true)
  List<Edit> edits(String line, String station) {
    return em
        .createQuery(
            "select e from SurveyEdit e where e.id.line = :line and e.id.station = :station",
            SurveyEdit.class)
        .setParameter("line", line)
        .setParameter("station", station)
        .getResultList()
        .stream()
        .map(SurveyEdit::edit)
        .toList();
  }

  @Transactional(readOnly = true)
  List<Board> boards() {
    var rows =
        em.createQuery(
                """
        select r.line, s.station, s.toward, r.dayKind, r.serviceDay, s.departed, r.grade, r.basis
        from OpenLine o join SurveyRide r on r.line = o.line
        join SurveyStop s on r.id.device = s.id.device and r.id.ride = s.id.ride
        where r.dayKind is not null and s.stopped = true
          and s.departed is not null and s.toward is not null
        order by r.line, s.station, r.dayKind, s.toward, s.departed, r.serviceDay
        """,
                Row.class)
            .getResultList();
    if (rows.isEmpty()) return List.of();
    var edits = new HashMap<Place, List<Edit>>();
    for (var edit :
        em.createQuery(
                "select e from SurveyEdit e join OpenLine o on o.line = e.id.line",
                SurveyEdit.class)
            .getResultList())
      edits.computeIfAbsent(edit.place(), k -> new ArrayList<>()).add(edit.edit());
    var seen = new java.util.LinkedHashMap<Place, List<Left>>();
    for (var row : rows)
      seen.computeIfAbsent(new Place(row.line, row.station), k -> new ArrayList<>())
          .add(new Left(row.toward, row.dayKind, row.day, row.minute, row.grade, row.basis));
    return seen.entrySet().stream()
        .map(e -> new Board(e.getKey(), shown(e, edits)))
        .filter(b -> !b.directions.isEmpty())
        .toList();
  }

  private static List<Direction> shown(
      Map.Entry<Place, List<Left>> seen, Map<Place, List<Edit>> edits) {
    return SurveyTable.shown(seen.getValue(), edits.getOrDefault(seen.getKey(), List.of()));
  }

  @Transactional
  boolean open(String line) {
    if (em.find(OpenLine.class, line) != null) return false;
    em.persist(new OpenLine(line, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)));
    return true;
  }

  @Transactional
  boolean close(String line) {
    var open = em.find(OpenLine.class, line);
    if (open == null) return false;
    em.remove(open);
    return true;
  }

  @Transactional
  boolean put(Place place, Edit edit) {
    var saved = em.find(SurveyEdit.class, SurveyEdit.key(place, edit));
    if (saved != null) {
      saved.fix(edit.fixed());
      return true;
    }
    boolean seen =
        SurveyTable.directions(surveys.departures(place.line, place.station)).stream()
            .filter(d -> d.toward().equals(edit.toward()) && d.day().equals(edit.day()))
            .flatMap(d -> d.departures().stream())
            .anyMatch(
                d ->
                    d.minute() == edit.minute()
                        && edit.grade().equals(d.grade() == null ? "" : d.grade()));
    if (!seen) return false;
    em.persist(new SurveyEdit(place, edit));
    return true;
  }

  @Transactional
  boolean drop(Place place, Edit edit) {
    var saved = em.find(SurveyEdit.class, SurveyEdit.key(place, edit));
    if (saved == null) return false;
    em.remove(saved);
    return true;
  }
}

@Entity
@Table(name = "open_lines")
class OpenLine {
  @Id
  @Column(length = 32)
  private String line;

  @Column(nullable = false)
  private LocalDateTime openedAt;

  protected OpenLine() {}

  OpenLine(String line, LocalDateTime openedAt) {
    this.line = line;
    this.openedAt = openedAt;
  }
}

@Entity
@Table(name = "survey_edits")
class SurveyEdit {
  @Embeddable
  record Key(
      @Column(length = 32) String line,
      @Column(length = 16) String station,
      @Column(length = 16) String toward,
      @Column(length = 8) String dayKind,
      @JdbcTypeCode(SqlTypes.SMALLINT) int minute,
      @Column(length = 32) String grade) {}

  @EmbeddedId private Key id;

  @JdbcTypeCode(SqlTypes.SMALLINT)
  private Integer fixed;

  protected SurveyEdit() {}

  SurveyEdit(OpenTimetables.Place place, Edit edit) {
    id = key(place, edit);
    fixed = edit.fixed();
  }

  static Key key(OpenTimetables.Place place, Edit edit) {
    return new Key(
        place.line(), place.station(), edit.toward(), edit.day(), edit.minute(), edit.grade());
  }

  void fix(@Nullable Integer minute) {
    fixed = minute;
  }

  OpenTimetables.Place place() {
    return new OpenTimetables.Place(id.line, id.station);
  }

  Edit edit() {
    return new Edit(id.toward, id.dayKind, id.minute, id.grade, fixed);
  }
}
