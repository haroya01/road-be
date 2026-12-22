package com.haroya.road.odpt;

import com.haroya.road.odpt.StationData.Departure;
import com.haroya.road.odpt.StationData.Exits;
import com.haroya.road.odpt.StationData.Survey;
import com.haroya.road.odpt.StationData.Timetable;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

@RestController
class StationInfoController {
  static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
  static final Instant END = LocalDate.of(2027, 3, 13).atStartOfDay(TOKYO).toInstant();
  private static final Set<String> HOLIDAYS =
      Set.of(
          "2026-01-01",
          "2026-01-12",
          "2026-02-11",
          "2026-02-23",
          "2026-03-20",
          "2026-04-29",
          "2026-05-03",
          "2026-05-04",
          "2026-05-05",
          "2026-05-06",
          "2026-07-20",
          "2026-08-11",
          "2026-09-21",
          "2026-09-22",
          "2026-09-23",
          "2026-10-12",
          "2026-11-03",
          "2026-11-23",
          "2027-01-01",
          "2027-01-11",
          "2027-02-11",
          "2027-02-23",
          "2027-03-21",
          "2027-03-22",
          "2027-04-29",
          "2027-05-03",
          "2027-05-04",
          "2027-05-05",
          "2027-07-19",
          "2027-08-11",
          "2027-09-20",
          "2027-09-23",
          "2027-10-11",
          "2027-11-03",
          "2027-11-23");
  private final EntityManager em;
  private final Clock clock;
  private final ObjectMapper mapper;
  private final Instant end;

  StationInfoController(EntityManager em, Clock clock, ObjectMapper mapper, FeedPolicy policy) {
    this.em = em;
    this.clock = clock;
    this.mapper = mapper;
    end = FeedTime.earlier(END, policy.challengeEnd());
  }

  record Source(String credit, String terms, Instant updated, LocalDate issued, Instant fetchedAt) {
    Source(StationData.Source file, Instant fetchedAt) {
      this(file.credit(), file.terms(), file.updated(), file.issued(), fetchedAt);
    }
  }

  record Passenger(
      String operator,
      Source source,
      List<String> railways,
      int year,
      int journeys,
      boolean includeAlighting,
      boolean stale) {}

  record Board(
      String operator,
      Source source,
      String line,
      String railway,
      String direction,
      Departure first,
      Departure last,
      List<Departure> next) {}

  record Exit(String operator, Source source, List<String> codes) {}

  record Info(
      LocalDate serviceDate,
      String calendar,
      boolean scheduledOnly,
      boolean specialScheduleUnverified,
      Instant validUntil,
      List<Passenger> passengers,
      List<Board> timetables,
      List<Exit> exits) {}

  @GetMapping("/api/stations/{id}/info")
  ResponseEntity<Info> info(@PathVariable String id) {
    var now = clock.instant();
    var local = now.atZone(TOKYO);
    var date = local.minusHours(3).toLocalDate();
    boolean special =
        (date.getMonthValue() == 12 && date.getDayOfMonth() >= 30)
            || (date.getMonthValue() == 1 && date.getDayOfMonth() <= 3);
    boolean publicHoliday =
        special || date.getDayOfWeek().getValue() == 7 || HOLIDAYS.contains(date.toString());
    boolean saturday = !publicHoliday && date.getDayOfWeek().getValue() == 6;
    String calendar = publicHoliday || saturday ? "SaturdayHoliday" : "Weekday";
    String separate = publicHoliday ? "Holiday" : saturday ? "Saturday" : calendar;
    int minute = local.getHour() * 60 + local.getMinute() + (local.getHour() < 3 ? 1440 : 0);
    var passengers = new ArrayList<Passenger>();
    var boards = new ArrayList<Board>();
    var exits = new ArrayList<Exit>();
    var rows =
        em.createQuery(
                "select d, r from StationData d join StationRun r on d.operatorId=r.operatorId where d.stationId=:id and d.serviceDay in ('Survey','Exits',:day,:separate) and (r.challenge=false or :active=true) order by d.operatorId, d.code",
                Object[].class)
            .setParameter("active", now.isBefore(end))
            .setParameter("id", id)
            .setParameter("day", calendar)
            .setParameter("separate", separate)
            .getResultList();
    for (var pair : rows) {
      var row = (StationData) pair[0];
      var run = (StationRun) pair[1];
      switch (row.serviceDay) {
        case "Survey" -> {
          var s = mapper.readValue(row.payload, Survey.class);
          passengers.add(
              new Passenger(
                  s.operator(),
                  new Source(s.source(), run.surveysFetchedAt),
                  s.railways(),
                  s.year(),
                  s.journeys(),
                  s.includeAlighting(),
                  local.getYear() - s.year() > 5));
        }
        case "Exits" -> {
          var e = mapper.readValue(row.payload, Exits.class);
          exits.add(
              new Exit(e.operator(), new Source(e.source(), run.stationsFetchedAt), e.codes()));
        }
        default -> {
          var t = mapper.readValue(row.payload, Timetable.class);
          var trains = t.departures();
          boards.add(
              new Board(
                  t.operator(),
                  new Source(t.source(), run.timetablesFetchedAt),
                  t.line(),
                  t.railway(),
                  t.direction(),
                  trains.getFirst(),
                  trains.getLast(),
                  trains.stream().filter(d -> d.minute() >= minute).limit(3).toList()));
        }
      }
    }
    Instant validUntil = now.truncatedTo(ChronoUnit.MINUTES).plusSeconds(60);
    if (now.isBefore(end)) validUntil = FeedTime.earlier(end, validUntil);
    if (now.isBefore(end) && !clock.instant().isBefore(end))
      throw OdptError.UNAVAILABLE.exception();
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(
            new Info(
                date,
                calendar,
                true,
                special || date.getYear() > 2027,
                validUntil,
                passengers,
                boards,
                exits));
  }
}
