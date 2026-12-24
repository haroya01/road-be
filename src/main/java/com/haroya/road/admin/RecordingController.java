package com.haroya.road.admin;

import com.haroya.road.riders.api.Recordings;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;

@Controller("adminRecordingController")
@ConditionalOnBooleanProperty("road.admin.enabled")
class RecordingController {
  private static final DateTimeFormatter FILE =
      DateTimeFormatter.ofPattern("uuuuMMdd-HHmm").withZone(ZoneId.of("Asia/Tokyo"));
  private final Recordings recordings;
  private final AdminRecordings desk;
  private final Clock clock;

  RecordingController(Recordings recordings, AdminRecordings desk, Clock clock) {
    this.recordings = recordings;
    this.desk = desk;
    this.clock = clock;
  }

  @GetMapping("/admin/recordings")
  String recordings(Model model) {
    model.addAttribute("labels", new DeskController.Labels(clock.instant()));
    model.addAttribute("inbox", recordings.inbox());
    return "admin/recordings";
  }

  @GetMapping("/admin/recordings/{name}")
  ResponseEntity<Void> recording(@PathVariable String name) {
    return recordings
        .download(name)
        .map(url -> ResponseEntity.status(303).location(url).<Void>build())
        .orElseGet(() -> ResponseEntity.notFound().build());
  }

  @GetMapping("/admin/recordings/pending.zip")
  void pending(HttpServletResponse response) throws IOException {
    var pending = recordings.inbox().pending();
    if (pending.isEmpty()) {
      response.setStatus(404);
      return;
    }
    response.setContentType("application/zip");
    response.setHeader(
        "Content-Disposition",
        "attachment; filename=\"recordings-" + FILE.format(clock.instant()) + ".zip\"");
    recordings.zip(pending, response.getOutputStream());
  }

  @PostMapping("/admin/recordings/handle")
  ResponseEntity<Void> handle(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session,
      @RequestParam(defaultValue = "") List<String> name,
      @RequestParam(defaultValue = "") List<String> shown,
      @RequestParam String action,
      HttpServletRequest request) {
    if (!Set.of("_csrf", "name", "shown", "action").containsAll(request.getParameterMap().keySet()))
      throw new IllegalArgumentException();
    switch (action) {
      case "HANDLE" -> desk.handle(session, name);
      case "ALL" -> desk.handle(session, shown);
      case "REOPEN" -> desk.reopen(session, name);
      default -> throw new IllegalArgumentException();
    }
    return ResponseEntity.status(303).header("Location", "/admin/recordings").build();
  }

  @ExceptionHandler({
    IllegalArgumentException.class,
    org.springframework.web.bind.MissingServletRequestParameterException.class
  })
  ResponseEntity<Void> invalid() {
    return ResponseEntity.badRequest().build();
  }

  @ExceptionHandler(Operator.Denied.class)
  ResponseEntity<Void> denied() {
    return ResponseEntity.status(403).build();
  }

  @ExceptionHandler(com.haroya.road.common.ApiException.class)
  void storage(HttpServletResponse response, com.haroya.road.common.ApiException error) {
    if (response.isCommitted()) throw error;
    response.resetBuffer();
    response.setStatus(503);
  }

  @ExceptionHandler({
    org.springframework.dao.DataAccessException.class,
    org.springframework.transaction.TransactionException.class
  })
  ResponseEntity<Void> unavailable() {
    return ResponseEntity.internalServerError().build();
  }
}
