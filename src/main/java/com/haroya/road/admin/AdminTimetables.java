package com.haroya.road.admin;

import com.haroya.road.riders.api.Timetables;
import com.haroya.road.riders.api.Timetables.Edit;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnBooleanProperty("road.admin.enabled")
class AdminTimetables {
  private final Timetables timetables;
  private final AdminAuthentication auth;
  private final AuditTrail audit;
  private final Clock clock;

  AdminTimetables(Timetables timetables, AdminAuthentication auth, AuditTrail audit, Clock clock) {
    this.timetables = timetables;
    this.auth = auth;
    this.audit = audit;
    this.clock = clock;
  }

  static UUID number(String line) {
    return UUID.nameUUIDFromBytes(line.getBytes(StandardCharsets.UTF_8));
  }

  @Transactional
  void open(AdminSession session, UUID number, String line) {
    auth.authorizeCase(session);
    if (!number(line).equals(number)) throw new IllegalArgumentException();
    if (timetables.lines().stream().noneMatch(l -> l.id().equals(line)))
      throw new AdminCases.Missing();
    session.consume(new AdminSession.Target(number, 0L, "OPEN", "TIMETABLE"), clock.instant());
    if (!timetables.open(line)) throw new AdminCases.Conflict();
    audit.persist("line/" + line, "OPEN", "TIMETABLE", "CLOSED", "OPEN");
  }

  @Transactional
  void close(AdminSession session, String line) {
    auth.authorizeCase(session);
    if (!timetables.close(line)) throw new AdminCases.Conflict();
    audit.persist("line/" + line, "CLOSE", "TIMETABLE", "OPEN", "CLOSED");
  }

  @Transactional
  void edit(AdminSession session, Edit edit, String action, @Nullable Integer minute) {
    auth.authorizeCase(session);
    boolean done =
        switch (action) {
          case "HIDE" -> timetables.hide(edit);
          case "UNDO" -> timetables.undo(edit);
          case "FIX" -> {
            if (minute == null) throw new IllegalArgumentException();
            yield timetables.fix(edit, minute);
          }
          default -> throw new IllegalArgumentException();
        };
    if (!done) throw new AdminCases.Conflict();
    audit.persist(
        String.join(
            "/",
            edit.line(),
            edit.station(),
            edit.toward(),
            edit.day(),
            Integer.toString(edit.minute())),
        action,
        "TIMETABLE",
        Integer.toString(edit.minute()),
        action.equals("FIX") ? Integer.toString(minute) : action);
  }
}
