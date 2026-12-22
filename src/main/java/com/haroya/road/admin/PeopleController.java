package com.haroya.road.admin;

import com.haroya.road.common.Tally;
import com.haroya.road.device.api.Accounts;
import com.haroya.road.device.api.Accounts.Reason;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;

@Controller
@ConditionalOnBooleanProperty("road.admin.enabled")
class PeopleController {
  private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu.MM.dd HH:mm");
  private static final Map<Reason, String> REASONS =
      Map.of(
          Reason.SPAM, "스팸",
          Reason.ABUSE, "괴롭힘",
          Reason.PERSONAL, "개인정보 노출",
          Reason.OTHER, "기타");
  private final Accounts accounts;
  private final AdminPeople people;
  private final List<Tally> tallies;
  private final Clock clock;

  PeopleController(Accounts accounts, AdminPeople people, List<Tally> tallies, Clock clock) {
    this.accounts = accounts;
    this.people = people;
    this.tallies = tallies.stream().sorted(Comparator.comparingInt(Tally::order)).toList();
    this.clock = clock;
  }

  record Row(String label, Tally.Counts counts) {}

  static final class Labels {
    public String time(LocalDateTime time) {
      return time == null ? "" : TIME.format(time.plusHours(9));
    }

    public String reason(Reason reason) {
      return REASONS.get(reason);
    }
  }

  @GetMapping("/admin/stats")
  String stats(Model model) {
    var now = clock.instant().atZone(TOKYO).toLocalDate();
    var today = now.atStartOfDay(TOKYO).toInstant();
    var week = now.minusDays(6).atStartOfDay(TOKYO).toInstant();
    model.addAttribute(
        "rows",
        tallies.stream().map(t -> new Row(t.label(), t.source().count(today, week))).toList());
    var days = accounts.signups(14);
    model.addAttribute("days", days);
    model.addAttribute(
        "most", Math.max(1, days.stream().mapToLong(Accounts.Day::count).max().orElse(1)));
    return "admin/stats";
  }

  @GetMapping("/admin/people")
  String search(@RequestParam(required = false) String nickname, Model model) {
    model.addAttribute("labels", new Labels());
    model.addAttribute("nickname", nickname);
    if (nickname != null) model.addAttribute("found", accounts.named(nickname).orElse(null));
    model.addAttribute("suspended", accounts.suspended());
    return "admin/people";
  }

  @GetMapping("/admin/people/{id}")
  String detail(@PathVariable UUID id, Model model) {
    model.addAttribute("labels", new Labels());
    model.addAttribute("person", accounts.find(id).orElseThrow(AdminCases.Missing::new));
    model.addAttribute("reasons", Reason.values());
    model.addAttribute("surveyor", people.surveyor(id));
    return "admin/person";
  }

  @GetMapping("/admin/cases/{number}/author")
  ResponseEntity<Void> author(@PathVariable UUID number) {
    return see(people.author(number).id());
  }

  @PostMapping("/admin/people/{id}/suspend")
  ResponseEntity<Void> suspend(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session,
      @PathVariable UUID id,
      @RequestParam String action,
      @RequestParam Reason reason,
      HttpServletRequest request) {
    CaseController.checkFields(request, Set.of("_csrf", "version", "action", "reason"));
    if (!action.equals("SUSPEND")) throw new IllegalArgumentException();
    people.change(session, id, true, reason.name());
    return see(id);
  }

  @PostMapping("/admin/people/{id}/lift")
  ResponseEntity<Void> lift(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session,
      @PathVariable UUID id,
      @RequestParam String action,
      @RequestParam String reason,
      HttpServletRequest request) {
    CaseController.checkFields(request, Set.of("_csrf", "version", "action", "reason"));
    if (!action.equals("LIFT") || !reason.equals("REVIEWED")) throw new IllegalArgumentException();
    people.change(session, id, false, reason);
    return see(id);
  }

  @PostMapping("/admin/people/{id}/survey")
  ResponseEntity<Void> survey(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session,
      @PathVariable UUID id,
      @RequestParam String action,
      @RequestParam String reason,
      HttpServletRequest request) {
    CaseController.checkFields(request, Set.of("_csrf", "version", "action", "reason"));
    if (!Set.of("APPOINT", "DISMISS").contains(action) || !reason.equals("SURVEY"))
      throw new IllegalArgumentException();
    people.survey(session, id, action.equals("APPOINT"));
    return see(id);
  }

  private static ResponseEntity<Void> see(UUID id) {
    return ResponseEntity.status(303).header("Location", "/admin/people/" + id).build();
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
