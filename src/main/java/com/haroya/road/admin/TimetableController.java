package com.haroya.road.admin;

import com.haroya.road.riders.api.Timetables.Edit;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalTime;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.util.UriComponentsBuilder;

@Controller("adminTimetableController")
@ConditionalOnBooleanProperty("road.admin.enabled")
class TimetableController {
  private static final int DAY_STARTS = 3, DAY = 24 * 60;
  private final AdminTimetables timetables;

  TimetableController(AdminTimetables timetables) {
    this.timetables = timetables;
  }

  @PostMapping("/admin/timetables/{number}/open")
  ResponseEntity<Void> open(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session,
      @PathVariable UUID number,
      @RequestParam String line,
      @RequestParam String station,
      @RequestParam String action,
      @RequestParam String reason,
      @RequestParam long version,
      HttpServletRequest request) {
    CaseController.checkFields(
        request, Set.of("_csrf", "version", "action", "reason", "line", "station"));
    if (!action.equals("OPEN") || !reason.equals("TIMETABLE") || version != 0)
      throw new IllegalArgumentException();
    timetables.open(session, number, line);
    return see(line, station);
  }

  @PostMapping("/admin/timetables/close")
  ResponseEntity<Void> close(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session,
      @RequestParam String line,
      @RequestParam String station,
      HttpServletRequest request) {
    CaseController.checkFields(request, Set.of("_csrf", "line", "station"));
    timetables.close(session, line);
    return see(line, station);
  }

  @PostMapping("/admin/timetables/edit")
  ResponseEntity<Void> edit(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session,
      @RequestParam String line,
      @RequestParam String station,
      @RequestParam String toward,
      @RequestParam String day,
      @RequestParam int minute,
      @RequestParam String grade,
      @RequestParam String action,
      @RequestParam(required = false) LocalTime time,
      HttpServletRequest request) {
    CaseController.checkFields(
        request,
        Set.of("_csrf", "line", "station", "toward", "day", "minute", "grade", "action", "time"));
    timetables.edit(
        session,
        new Edit(line, station, toward, day, minute, grade),
        action,
        time == null ? null : minute(time));
    return see(line, station);
  }

  private static int minute(LocalTime time) {
    int minute = time.getHour() * 60 + time.getMinute();
    return time.getHour() < DAY_STARTS ? minute + DAY : minute;
  }

  private static ResponseEntity<Void> see(String line, String station) {
    var address = UriComponentsBuilder.fromPath("/admin/timetables").queryParam("line", "{line}");
    if (!station.isEmpty()) address.queryParam("station", "{station}");
    var place = station.isEmpty() ? new Object[] {line} : new Object[] {line, station};
    return ResponseEntity.status(303).location(address.encode().build(place)).build();
  }

  @ExceptionHandler({
    IllegalArgumentException.class,
    org.springframework.web.bind.MissingServletRequestParameterException.class,
    org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class
  })
  ResponseEntity<Void> invalid() {
    return ResponseEntity.badRequest().build();
  }

  @ExceptionHandler({
    org.springframework.dao.DataAccessException.class,
    org.springframework.transaction.TransactionException.class
  })
  ResponseEntity<Void> unavailable() {
    return ResponseEntity.internalServerError().build();
  }

  @ExceptionHandler(AdminCases.Missing.class)
  @ResponseStatus(HttpStatus.NOT_FOUND)
  String missing() {
    return "admin/nobody";
  }

  @ExceptionHandler(Operator.Denied.class)
  ResponseEntity<Void> denied() {
    return ResponseEntity.status(403).build();
  }

  @ExceptionHandler(AdminCases.Conflict.class)
  @ResponseStatus(HttpStatus.CONFLICT)
  String conflict() {
    return "admin/conflict";
  }
}
