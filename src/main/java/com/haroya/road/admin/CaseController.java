package com.haroya.road.admin;

import com.haroya.road.device.api.AppleStatus;
import com.haroya.road.moderation.api.CaseActions.Decision;
import com.haroya.road.moderation.api.CaseQuery;
import com.haroya.road.moderation.api.CaseQuery.*;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.odpt.api.OdptStatus;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
@ConditionalOnBooleanProperty("road.admin.enabled")
@RequestMapping("/admin/cases")
class CaseController {
  private final AppleStatus apple;
  private final OdptStatus odpt;
  private final CaseQuery cases;
  private final AdminCases service;
  private final Clock clock;
  private final Semaphore photos = new Semaphore(1);
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu.MM.dd HH:mm");
  private static final Map<Kind, String> KINDS =
      Map.of(
          Kind.PROFILE,
          "프로필",
          Kind.COMMUNITY,
          "노선 글",
          Kind.FLAG,
          "사람 깃발",
          Kind.CARD,
          "카드",
          Kind.NOTE,
          "역 글");
  private static final Map<Decision, String> ACTIONS =
      Map.of(
          Decision.HIDE,
          "숨김",
          Decision.DISMISS,
          "기각",
          Decision.RESTORE,
          "복원",
          Decision.CLOSE,
          "종결");

  CaseController(
      CaseQuery cases, AdminCases service, Clock clock, AppleStatus apple, OdptStatus odpt) {
    this.apple = apple;
    this.odpt = odpt;
    this.cases = cases;
    this.service = service;
    this.clock = clock;
  }

  @ModelAttribute
  void labels(Model model) {
    model.addAttribute("kinds", KINDS);
    model.addAttribute("actions", ACTIONS);
    model.addAttribute("labels", new Labels());
  }

  static final class Labels {
    public String reason(String code) {
      return switch (code) {
        case "personal" -> "개인정보 노출";
        case "abuse" -> "괴롭힘";
        case "spam" -> "스팸";
        case null -> "분류 없음";
        default -> "기타";
      };
    }

    public String time(LocalDateTime time) {
      return time == null ? "" : TIME.format(time.plusHours(9));
    }

    public String status(Summary item) {
      return switch (item.hiddenBy()) {
        case AUTO -> "자동 숨김";
        case MANUAL -> "수동 숨김";
        case NONE -> item.pending() > 0 ? "미처리" : "종결";
      };
    }
  }

  @GetMapping
  String inbox(
      @RequestParam(defaultValue = "PENDING") CaseQuery.Queue queue,
      @RequestParam(required = false) Kind kind,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "false") boolean next,
      HttpServletResponse response,
      Model model) {
    var page = cases.page(queue, kind, decode(cursor));
    if (next && queue == CaseQuery.Queue.PENDING && !page.items().isEmpty()) {
      response.setStatus(303);
      response.setHeader("Location", "/admin/cases/" + page.items().getFirst().number());
      return null;
    }
    var key =
        switch (apple.key()) {
          case MISSING -> "없음";
          case PRESENT -> "있음";
          case REJECTED -> "거절";
        };
    model.addAttribute(
        "credentials",
        "애플 연결 해제 키 "
            + key
            + " · 대기 "
            + apple.pending()
            + "건 · ODPT 일반 "
            + label(odpt.standard())
            + " · 챌린지 "
            + label(odpt.challenge()));
    model.addAttribute("page", page);
    model.addAttribute("queue", queue.name());
    model.addAttribute("kind", kind);
    model.addAttribute("types", Kind.values());
    if (page.oldest() != null) {
      long minutes =
          Math.max(
              0,
              Duration.between(page.oldest().toInstant(ZoneOffset.UTC), clock.instant())
                  .toMinutes());
      model.addAttribute(
          "age", minutes < 60 ? minutes + "분" : minutes / 60 + "시간 " + minutes % 60 + "분");
    }
    if (page.next() != null)
      model.addAttribute("next", page.next().time() + "_" + page.next().number());
    return "admin/cases";
  }

  private static String label(OdptStatus.State state) {
    return switch (state) {
      case MISSING -> "없음";
      case PRESENT -> "있음";
      case REJECTED -> "거절";
    };
  }

  private Cursor decode(String cursor) {
    if (cursor == null) return null;
    String[] parts = cursor.split("_", -1);
    if (parts.length != 2) throw new IllegalArgumentException();
    return new Cursor(LocalDateTime.parse(parts[0]), UUID.fromString(parts[1]));
  }

  @GetMapping("/{number}")
  String detail(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session,
      @PathVariable UUID number,
      @RequestParam(required = false) Long round,
      @RequestParam(defaultValue = "0") long after,
      @RequestParam(defaultValue = "false") boolean open,
      Model model) {
    var detail = service.detail(number, round, after, open);
    var item = detail.item();
    model.addAttribute("item", item);
    model.addAttribute("source", detail.material().source());
    model.addAttribute("archived", detail.material().archived());
    model.addAttribute("photos", detail.material().source().photos());
    model.addAttribute("history", detail.history());
    model.addAttribute("round", detail.round());
    model.addAttribute("latest", item.latestRound());
    model.addAttribute("open", open);
    model.addAttribute("after", after);
    var choices = Arrays.stream(Decision.values()).filter(detail::allowed).toList();
    model.addAttribute("choices", choices);
    if (!choices.isEmpty() && detail.round() == item.latestRound())
      model.addAttribute("operation", session.issueForm(detail.material().source().review(item)));
    return "admin/case";
  }

  @PostMapping("/{number}/decision")
  ResponseEntity<Void> decide(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session,
      @PathVariable UUID number,
      @RequestParam UUID operation,
      @RequestParam long version,
      @RequestParam Decision action,
      @RequestParam AdminCases.Reason reason,
      HttpServletRequest request) {
    checkFields(request, Set.of("_csrf", "operation", "version", "action", "reason"));
    service.decide(session, number, new AdminCases.Command(operation, version, action, reason));
    return ResponseEntity.status(303).header("Location", "/admin/cases/" + number).build();
  }

  @PostMapping("/{number}/photo")
  ResponseEntity<byte[]> photo(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session,
      @PathVariable UUID number,
      @RequestParam UUID caseNumber,
      @RequestParam(defaultValue = "0") int position,
      @RequestParam long version,
      HttpServletRequest request) {
    checkFields(request, Set.of("_csrf", "caseNumber", "version", "position"));
    if (!caseNumber.equals(number)) throw new AdminCases.Missing();
    if (!photos.tryAcquire()) return ResponseEntity.status(429).build();
    try {
      return ResponseEntity.ok()
          .contentType(MediaType.IMAGE_JPEG)
          .body(service.photo(session, number, version, position));
    } finally {
      photos.release();
    }
  }

  private void checkFields(HttpServletRequest request, Set<String> fields) {
    request
        .getParameterMap()
        .forEach(
            (name, values) -> {
              if (!fields.contains(name) || values.length != 1)
                throw new IllegalArgumentException();
            });
  }

  @ExceptionHandler({
    IllegalArgumentException.class,
    DateTimeException.class,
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
  ResponseEntity<Void> missing() {
    return ResponseEntity.notFound().build();
  }

  @ExceptionHandler(Operator.Denied.class)
  ResponseEntity<Void> denied() {
    return ResponseEntity.status(403).build();
  }

  @ExceptionHandler(AdminCases.Conflict.class)
  @ResponseStatus(org.springframework.http.HttpStatus.CONFLICT)
  String conflict() {
    return "admin/conflict";
  }
}
