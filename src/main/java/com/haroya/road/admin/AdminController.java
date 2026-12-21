package com.haroya.road.admin;

import static com.haroya.road.admin.AdminSession.Purpose.*;

import com.haroya.road.admin.AdminSession.Purpose;
import com.haroya.road.admin.AdminSession.Target;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.XorCsrfTokenRequestAttributeHandler;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
@ConditionalOnBooleanProperty("road.admin.enabled")
class AdminController {
  private final AdminAuthentication auth;
  private final AdminSessions sessions;
  private final SshApprovals approvals;
  private final Clock clock;
  private final AuditTrail audit;

  AdminController(
      AdminAuthentication auth,
      AdminSessions sessions,
      SshApprovals approvals,
      Clock clock,
      AuditTrail audit) {
    this.auth = auth;
    this.sessions = sessions;
    this.approvals = approvals;
    this.clock = clock;
    this.audit = audit;
  }

  @GetMapping({"/admin/login", "/enroll"})
  String page(@RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session, Model model) {
    model.addAttribute("granted", session.generation > 0);
    model.addAttribute("pending", session.pending);
    return session.internal ? "admin/enroll" : "admin/login";
  }

  @GetMapping(
      value = {"/enroll/passkey.js", "/admin/assets/passkey.js"},
      produces = "text/javascript")
  @ResponseBody
  byte[] script() throws IOException {
    return new ClassPathResource("admin/passkey.js").getContentAsByteArray();
  }

  @GetMapping(
      value = {"/enroll/auth.css", "/admin/assets/auth.css"},
      produces = "text/css")
  @ResponseBody
  byte[] stylesheet() throws IOException {
    return new ClassPathResource("admin/auth.css").getContentAsByteArray();
  }

  @PostMapping("/enroll/approve")
  String approve(HttpServletRequest request, HttpServletResponse response, Model model) {
    var current = (AdminSession) request.getAttribute(AdminSessions.ATTRIBUTE);
    AdminSession session;
    try {
      Operator.require(current.generation == 0);
      var approval =
          approvals.verify(request.getParameter("purpose"), request.getParameter("approval"));
      long generation = auth.approve(approval);
      approvals.discard(approval);
      session = sessions.open(request, response, true, generation);
    } catch (Operator.Denied denied) {
      audit.persist(request.getRequestURI(), "REJECT", "APPROVAL", "ATTEMPT", "DENIED");
      response.setStatus(403);
      model.addAttribute("rejected", true);
      return page(current, model);
    }
    new XorCsrfTokenRequestAttributeHandler().handle(request, response, () -> session.csrf);
    return page(session, model);
  }

  private static Purpose purpose(HttpServletRequest request) {
    String path = request.getRequestURI();
    return switch (path.substring(0, path.lastIndexOf('/'))) {
      case "/enroll/register" -> REGISTER;
      case "/enroll/confirm" -> CONFIRM;
      case "/admin/auth" -> LOGIN;
      case "/admin/reauth" -> REAUTH;
      default -> throw new Operator.Denied();
    };
  }

  @PostMapping({
    "/enroll/register/options",
    "/enroll/confirm/options",
    "/admin/auth/options",
    "/admin/reauth/options"
  })
  ResponseEntity<byte[]> options(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session, HttpServletRequest request)
      throws IOException {
    var purpose = purpose(request);
    Target target =
        purpose == REAUTH ? Passkeys.JSON.readValue(request.getInputStream(), Target.class) : null;
    Operator.require(purpose != REAUTH || target != null);
    var challenge = auth.options(session, purpose, target);
    sessions.issue(session, challenge);
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_JSON)
        .body(Passkeys.JSON.writeValueAsBytes(challenge.options()));
  }

  @PostMapping({
    "/enroll/register/verify",
    "/enroll/confirm/verify",
    "/admin/auth/verify",
    "/admin/reauth/verify"
  })
  ResponseEntity<Void> verify(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session,
      HttpServletRequest request,
      HttpServletResponse response)
      throws IOException {
    var purpose = purpose(request);
    var challenge = session.take(purpose, clock.instant());
    var result = auth.verify(session, challenge, request.getInputStream().readAllBytes());
    switch (purpose) {
      case REGISTER -> session.pending = true;
      case CONFIRM -> sessions.close(request, response, true);
      case LOGIN -> sessions.login(request, response, challenge.generation(), result);
      case REAUTH -> session.verified(challenge.target(), clock.instant());
    }
    return ResponseEntity.noContent().build();
  }

  @PostMapping("/admin/logout")
  ResponseEntity<Void> logout(
      @RequestAttribute(AdminSessions.ATTRIBUTE) AdminSession session,
      HttpServletRequest request,
      HttpServletResponse response) {
    auth.logout(session);
    sessions.close(request, response, false);
    return ResponseEntity.status(303).header("Location", "/admin/login").build();
  }

  @ExceptionHandler({Operator.Denied.class, tools.jackson.core.JacksonException.class})
  ResponseEntity<Void> denied(HttpServletRequest request) {
    audit.persist(request.getRequestURI(), "REJECT", "INVALID", "ATTEMPT", "DENIED");
    return ResponseEntity.status(403).build();
  }
}
