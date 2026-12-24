package com.haroya.road.admin;

import com.haroya.road.config.EntryPoint;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.web.DefaultSecurityFilterChain;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.*;

@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty("road.admin.enabled")
class AdminSecurity {
  private static final String NUMBER =
      "/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
  private static final String CASE_PATH = "/admin/cases" + NUMBER;
  private static final String NOTICE_PATH = "/admin/notices" + NUMBER;
  private static final String PERSON_PATH = "/admin/people" + NUMBER;
  private static final String TIMETABLE_PATH = "/admin/timetables" + NUMBER;
  private static final String BUNDLE = "/admin/cards/bundle";
  private static final int MAX_BUNDLE = 20 * 1024 * 1024;
  private static final Set<String> PUBLIC =
      Set.of(
          "/admin/auth/options",
          "/admin/auth/verify",
          "/admin/logout",
          "/admin/reauth/options",
          "/admin/reauth/verify");
  private static final Set<String> INTERNAL =
      Set.of(
          "/enroll/approve",
          "/enroll/register/options",
          "/enroll/register/verify",
          "/enroll/confirm/options",
          "/enroll/confirm/verify");
  private final AdminAuthentication auth;
  private final AdminSessions sessions;
  private final String host;
  private final Clock clock;
  private final AuditTrail audit;
  private final Semaphore verifications = new Semaphore(2);

  AdminSecurity(
      AdminAuthentication auth,
      AdminSessions sessions,
      @Value("${road.admin.host}") String host,
      Clock clock,
      AuditTrail audit) {
    this.auth = auth;
    this.sessions = sessions;
    this.host = host;
    this.clock = clock;
    this.audit = audit;
  }

  @Bean
  @Order(10)
  SecurityFilterChain internalChain() {
    return chain(EntryPoint.INTERNAL);
  }

  @Bean
  @Order(20)
  SecurityFilterChain adminChain() {
    return chain(EntryPoint.ADMIN);
  }

  private SecurityFilterChain chain(EntryPoint entry) {
    var csrf = new CsrfFilter(new SessionCsrf());
    csrf.setAccessDeniedHandler((request, response, error) -> deny(request, response, "CSRF"));
    Filter gate =
        (request, response, next) ->
            filter(
                (HttpServletRequest) request,
                (HttpServletResponse) response,
                next,
                entry == EntryPoint.INTERNAL);
    return new DefaultSecurityFilterChain(entry, gate, csrf);
  }

  private void filter(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain, boolean internal)
      throws IOException, ServletException {
    response.setHeader("Cache-Control", "no-store");
    response.setHeader("Referrer-Policy", "same-origin");
    response.setHeader("X-Content-Type-Options", "nosniff");
    response.setHeader("X-Frame-Options", "DENY");
    response.setHeader(
        "Content-Security-Policy",
        "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; connect-src 'self'; form-action 'self'; base-uri 'none'; object-src 'none'; frame-ancestors 'none'");
    String path = request.getRequestURI();
    boolean get = request.getMethod().equals("GET");
    boolean page = get && path.equals(internal ? "/enroll" : "/admin/login");
    boolean asset =
        get
            && (internal
                    ? Set.of("/enroll/passkey.js", "/enroll/auth.css")
                    : Set.of(
                        "/admin/assets/passkey.js",
                        "/admin/assets/cards.js",
                        "/admin/assets/auth.css"))
                .contains(path);
    boolean view =
        !internal
            && get
            && (path.equals("/admin/cases")
                || path.matches(CASE_PATH)
                || path.matches(CASE_PATH + "/author")
                || path.equals("/admin/notices")
                || path.matches(NOTICE_PATH)
                || path.equals("/admin/stats")
                || path.equals("/admin/timetables")
                || path.equals("/admin/recordings")
                || path.matches("/admin/recordings/[a-z0-9.-]{1,80}")
                || path.equals("/admin/cards")
                || path.matches("/admin/cards/[A-Za-z0-9-]{1,32}/[0-9a-f]{64}")
                || path.equals("/admin/people")
                || path.matches(PERSON_PATH));
    boolean submit =
        !internal
            && request.getMethod().equals("POST")
            && (path.matches(CASE_PATH + "/(decision|photo)")
                || path.equals("/admin/notices")
                || path.matches(NOTICE_PATH + "/(test|send)")
                || path.matches(TIMETABLE_PATH + "/open")
                || path.matches("/admin/timetables/(close|edit)")
                || path.equals("/admin/recordings/handle")
                || path.equals("/admin/cards")
                || path.equals(BUNDLE)
                || path.matches(PERSON_PATH + "/(suspend|lift|survey)"));
    boolean post =
        submit
            || (request.getMethod().equals("POST")
                && (internal ? INTERNAL : PUBLIC).contains(path));
    if (request.getDispatcherType() != DispatcherType.REQUEST
        || !host.equalsIgnoreCase(request.getServerName())
        || request.getHeader("Forwarded") != null
        || request.getHeader("X-Forwarded-Host") != null
        || request.getHeader("X-Forwarded-Port") != null
        || (!view && request.getQueryString() != null)
        || !(page || asset || post || view)) {
      response.setStatus(404);
      return;
    }
    if (asset) {
      chain.doFilter(request, response);
      return;
    }
    if (!view && !submit && !sessions.allow(path, request.getRemoteAddr())) {
      limited(request, response);
      return;
    }
    if (post
        && (!Collections.list(request.getHeaders("Origin"))
                .equals(List.of("https://" + host + (internal ? ":8443" : "")))
            || request.getContentLengthLong() < 0
            || request.getContentLengthLong() > (path.equals(BUNDLE) ? MAX_BUNDLE : 65536)
            || !(path.equals(BUNDLE)
                    ? "application/zip"
                    : (submit || path.equals("/enroll/approve") || path.equals("/admin/logout"))
                        ? "application/x-www-form-urlencoded"
                        : "application/json")
                .equals(request.getContentType()))) {
      deny(request, response, "INPUT");
      return;
    }
    var session = sessions.lookup(request, internal);
    boolean fresh = session == null && page;
    if (fresh) session = sessions.open(request, response, internal, 0);
    if (session == null) {
      if (page) limited(request, response);
      else deny(request, response, "SESSION");
      return;
    }
    synchronized (session) {
      if (!fresh && sessions.lookup(request, internal) != session) {
        deny(request, response, "SESSION");
        return;
      }
      request.setAttribute(AdminSessions.ATTRIBUTE, session);
      boolean verify = path.endsWith("/verify");
      if (verify && !verifications.tryAcquire()) {
        limited(request, response);
        return;
      }
      boolean login = path.equals("/admin/auth/verify");
      if (login && !sessions.reserveLogin()) {
        verifications.release();
        limited(request, response);
        return;
      }
      try {
        if (session.generation > 0) {
          if (!internal) sessions.restore(request);
          if (page || view) auth.validate(session);
        } else if (view
            || (post
                && !(internal
                    ? path.equals("/enroll/approve")
                    : path.startsWith("/admin/auth/")))) {
          deny(request, response, "SESSION");
          return;
        }
        chain.doFilter(request, response);
        if (response.getStatus() < 400) session.touch(clock.instant());
      } catch (Operator.Denied denied) {
        sessions.close(request, response, internal);
        deny(request, response, "EXPIRED");
      } finally {
        if (login) sessions.releaseLogin();
        if (verify) verifications.release();
      }
    }
  }

  private void limited(HttpServletRequest request, HttpServletResponse response) {
    audit.persist(request.getRequestURI(), "REJECT", "LIMIT", "ATTEMPT", "DENIED");
    response.setHeader("Retry-After", "60");
    response.setStatus(429);
  }

  private void deny(HttpServletRequest request, HttpServletResponse response, String reason) {
    if (!request.getRequestURI().startsWith("/admin/cases"))
      audit.persist(request.getRequestURI(), "REJECT", reason, "ATTEMPT", "DENIED");
    response.setStatus(403);
  }

  private static final class SessionCsrf implements CsrfTokenRepository {
    @Override
    public CsrfToken loadToken(HttpServletRequest request) {
      return ((AdminSession) request.getAttribute(AdminSessions.ATTRIBUTE)).csrf;
    }

    @Override
    public CsrfToken generateToken(HttpServletRequest request) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void saveToken(
        CsrfToken token, HttpServletRequest request, HttpServletResponse response) {
      throw new UnsupportedOperationException();
    }
  }
}
