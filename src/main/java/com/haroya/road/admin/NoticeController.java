package com.haroya.road.admin;

import com.haroya.road.push.api.Notices;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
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
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;

@Controller
@ConditionalOnBooleanProperty("road.admin.enabled")
@RequestMapping("/admin/notices")
class NoticeController {
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu.MM.dd HH:mm");
  private final Notices notices;
  private final AdminNotices service;

  NoticeController(Notices notices, AdminNotices service) {
    this.notices = notices;
    this.service = service;
  }

  static final class Labels {
    private static final Map<Notices.State, String> STATES =
        Map.of(
            Notices.State.DRAFT, "보내기 전",
            Notices.State.SENDING, "보내는 중",
            Notices.State.SENT, "보냄",
            Notices.State.STOPPED, "멈춤");

    public String time(LocalDateTime time) {
      return time == null ? "" : TIME.format(time.plusHours(9));
    }

    public String state(Notices.State state) {
      return STATES.get(state);
    }

    public String test(Notices.Delivery result) {
      return switch (result) {
        case SENT -> "보냈습니다. 폰을 확인하세요.";
        case NO_DEVICE -> "그 닉네임으로 알림을 켠 폰이 없습니다.";
        case REJECTED -> "애플이 푸시 키를 거절했습니다.";
        case UNAVAILABLE -> "애플 서버가 답하지 않았습니다. 잠시 뒤 다시 하세요.";
      };
    }
  }

  @ModelAttribute
  void status(Model model) {
    model.addAttribute("labels", new Labels());
    model.addAttribute("ready", notices.ready());
    model.addAttribute("subscribers", notices.subscribers());
  }

  @GetMapping
  String list(Model model) {
    model.addAttribute("items", notices.recent());
    model.addAttribute("links", notices.links());
    return "admin/notices";
  }

  @PostMapping
  ResponseEntity<Void> create(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session,
      @RequestParam String title,
      @RequestParam String body,
      @RequestParam String link,
      HttpServletRequest request) {
    CaseController.checkFields(request, Set.of("_csrf", "title", "body", "link"));
    return see(service.create(session, title, body, link));
  }

  @GetMapping("/{id}")
  String detail(@PathVariable UUID id, Model model) {
    model.addAttribute("item", notices.find(id).orElseThrow(AdminCases.Missing::new));
    return "admin/notice";
  }

  @PostMapping("/{id}/test")
  String test(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session,
      @PathVariable UUID id,
      @RequestParam String nickname,
      HttpServletRequest request,
      Model model) {
    CaseController.checkFields(request, Set.of("_csrf", "nickname"));
    model.addAttribute("tested", service.test(session, id, nickname));
    model.addAttribute("nickname", nickname);
    return detail(id, model);
  }

  @PostMapping("/{id}/send")
  ResponseEntity<Void> send(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session,
      @PathVariable UUID id,
      @RequestParam String action,
      @RequestParam String reason,
      @RequestParam long version,
      HttpServletRequest request) {
    CaseController.checkFields(request, Set.of("_csrf", "action", "reason", "version"));
    if (!"SEND".equals(action) || !"NOTICE".equals(reason) || version != 0)
      throw new IllegalArgumentException();
    service.send(session, id);
    return see(id);
  }

  private static ResponseEntity<Void> see(UUID id) {
    return ResponseEntity.status(303).header("Location", "/admin/notices/" + id).build();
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
  ResponseEntity<Void> missing() {
    return ResponseEntity.notFound().build();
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
