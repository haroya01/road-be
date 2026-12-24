package com.haroya.road.admin;

import com.haroya.road.catalog.api.CardCatalog;
import com.haroya.road.common.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

@Controller("adminCardController")
@ConditionalOnBooleanProperty("road.admin.enabled")
class CardController {
  private final CardCatalog catalog;
  private final AdminCards desk;
  private final Clock clock;

  CardController(CardCatalog catalog, AdminCards desk, Clock clock) {
    this.catalog = catalog;
    this.desk = desk;
    this.clock = clock;
  }

  @GetMapping("/admin/cards")
  String cards(Model model) {
    var entries = catalog.entries();
    model.addAttribute("labels", new DeskController.Labels(clock.instant()));
    model.addAttribute("drafts", entries.stream().filter(e -> e.draft() != null).toList());
    model.addAttribute("open", entries.stream().filter(e -> e.live() != null).toList());
    return "admin/cards";
  }

  @GetMapping(value = "/admin/assets/cards.js", produces = "text/javascript")
  @ResponseBody
  byte[] script() throws IOException {
    return new ClassPathResource("admin/cards.js").getContentAsByteArray();
  }

  @GetMapping("/admin/cards/{code}/{hash}")
  ResponseEntity<byte[]> photo(@PathVariable String code, @PathVariable String hash) {
    return catalog
        .photo(code, hash)
        .map(jpeg -> ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).body(jpeg))
        .orElseGet(() -> ResponseEntity.notFound().build());
  }

  @PostMapping("/admin/cards/bundle")
  ResponseEntity<Void> load(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session, HttpServletRequest request)
      throws IOException {
    desk.load(session, request.getInputStream());
    return ResponseEntity.noContent().build();
  }

  @PostMapping("/admin/cards")
  ResponseEntity<Void> change(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session,
      @RequestParam(defaultValue = "") List<String> code,
      @RequestParam String action,
      HttpServletRequest request) {
    CaseController.checkFields(request, Set.of("_csrf", "code", "action"));
    switch (action) {
      case "OPEN" -> desk.publish(session, code);
      case "CLOSE" -> desk.withdraw(session, code);
      case "DISCARD" -> desk.discard(session, code);
      default -> throw new IllegalArgumentException();
    }
    return ResponseEntity.status(303).header("Location", "/admin/cards").build();
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ResponseEntity<String> refused(IllegalArgumentException error, HttpServletRequest request) {
    boolean bundle = request.getRequestURI().endsWith("/bundle");
    return ResponseEntity.badRequest()
        .contentType(MediaType.valueOf("text/plain;charset=UTF-8"))
        .body(bundle && error.getMessage() != null ? error.getMessage() : "");
  }

  @ExceptionHandler({
    ZipException.class,
    org.springframework.web.bind.MissingServletRequestParameterException.class
  })
  ResponseEntity<Void> invalid() {
    return ResponseEntity.badRequest().build();
  }

  @ExceptionHandler(Operator.Denied.class)
  ResponseEntity<Void> denied() {
    return ResponseEntity.status(403).build();
  }

  @ExceptionHandler(ApiException.class)
  ResponseEntity<Void> storage() {
    return ResponseEntity.status(503).build();
  }

  @ExceptionHandler({
    org.springframework.dao.DataAccessException.class,
    org.springframework.transaction.TransactionException.class
  })
  ResponseEntity<Void> unavailable() {
    return ResponseEntity.internalServerError().build();
  }
}
