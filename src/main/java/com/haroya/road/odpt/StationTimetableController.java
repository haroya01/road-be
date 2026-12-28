package com.haroya.road.odpt;

import com.haroya.road.common.ApiException;
import com.haroya.road.odpt.StationData.Departure;
import com.haroya.road.odpt.StationData.Timetable;
import com.haroya.road.odpt.StationInfoController.Source;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

@RestController
class StationTimetableController {
  private final EntityManager em;
  private final Clock clock;
  private final ObjectMapper mapper;
  private final Instant end;

  StationTimetableController(
      EntityManager em, Clock clock, ObjectMapper mapper, FeedPolicy policy) {
    this.em = em;
    this.clock = clock;
    this.mapper = mapper;
    end = policy.stationEnd();
  }

  record Board(
      String operator,
      Source source,
      String railway,
      String direction,
      List<Departure> departures) {}

  record Day(
      LocalDate serviceDate,
      String calendar,
      boolean specialScheduleUnverified,
      String line,
      List<Board> timetables) {}

  @GetMapping("/api/stations/{id}/timetable/{line}")
  ResponseEntity<Day> day(
      @PathVariable String id,
      @PathVariable String line,
      @RequestParam(required = false) LocalDate date) {
    var now = clock.instant();
    var today = ServiceDay.at(now);
    var service = date == null ? today : ServiceDay.on(date);
    if (service.date().isBefore(today.date().minusDays(1))
        || service.date().isAfter(today.date().plusDays(7))) throw ApiException.badRequest("date");
    boolean active =
        now.isBefore(end)
            && service.date().atStartOfDay(ServiceDay.TOKYO).toInstant().isBefore(end);
    var boards = new ArrayList<Board>();
    var calendar = new StationCalendar(service, id);
    var rows =
        em.createQuery(
                """
                select d.payload, r.timetablesFetchedAt, d.operatorId, d.serviceDay from StationData d
                join StationRun r on d.operatorId=r.operatorId
                where d.stationId=:id and d.serviceDay in (:day,:separate)
                and (r.challenge=false or :active=true) order by d.operatorId, d.code
                """,
                Object[].class)
            .setParameter("id", id)
            .setParameter("day", service.calendar())
            .setParameter("separate", calendar.separate())
            .setParameter("active", active)
            .getResultList();
    for (var row : rows) {
      var table = mapper.readValue((String) row[0], Timetable.class);
      if (line.equals(table.line()) && calendar.accepts((String) row[2], line, (String) row[3]))
        boards.add(
            new Board(
                table.operator(),
                new Source(table.source(), (Instant) row[1]),
                table.railway(),
                table.direction(),
                table.departures()));
    }
    var shown = calendar.summary();
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(new Day(shown.date(), shown.calendar(), shown.unverified(), line, boards));
  }
}
