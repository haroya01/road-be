package com.haroya.road.admin;

import static com.haroya.road.admin.Operator.require;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.webauthn.authentication.WebAuthnAuthentication;
import org.springframework.stereotype.Component;

@Component
class AdminSessions {
  static final String ATTRIBUTE = "adminSession";
  private static final String INTERNAL = "__Host-enroll";
  private final Clock clock;
  private int loggingIn;
  private final Map<String, AdminSession> sessions = new HashMap<>();
  private final Map<String, ArrayDeque<Attempt>> attempts = new HashMap<>();
  private final HttpSessionSecurityContextRepository contexts =
      new HttpSessionSecurityContextRepository();

  private record Attempt(Instant at, String address) {}

  AdminSessions(Clock clock) {
    this.clock = clock;
  }

  synchronized boolean allow(String path, String address) {
    var window = attempts.computeIfAbsent(path, k -> new ArrayDeque<>());
    var now = clock.instant();
    while (!window.isEmpty() && !window.getFirst().at.plusSeconds(60).isAfter(now))
      window.removeFirst();
    if (window.size() >= 60 || window.stream().filter(a -> a.address.equals(address)).count() >= 10)
      return false;
    window.addLast(new Attempt(now, address));
    return true;
  }

  private String id(HttpServletRequest request, boolean internal) {
    if (!internal) {
      var session = request.getSession(false);
      return session == null ? null : session.getId();
    }
    if (request.getCookies() != null) {
      for (Cookie cookie : request.getCookies())
        if (INTERNAL.equals(cookie.getName())) return cookie.getValue();
    }
    return null;
  }

  synchronized AdminSession lookup(HttpServletRequest request, boolean internal) {
    var now = clock.instant();
    sessions.values().removeIf(s -> !s.valid(now));
    var session = sessions.get(id(request, internal));
    return session != null && session.internal == internal ? session : null;
  }

  synchronized boolean reserveLogin() {
    if (loggingIn + sessions.values().stream().filter(s -> !s.internal && s.generation > 0).count()
        >= 3) return false;
    loggingIn++;
    return true;
  }

  synchronized void releaseLogin() {
    loggingIn--;
  }

  synchronized AdminSession open(
      HttpServletRequest request, HttpServletResponse response, boolean internal, long generation) {
    var now = clock.instant();
    if (generation == 0
        && sessions.values().stream()
                .filter(s -> s.generation == 0 && s.internal == internal)
                .count()
            >= (internal ? 4 : 60)) return null;
    if (generation > 0 && internal)
      sessions.values().removeIf(s -> s.generation > 0 && s.generation < generation);
    var previous = id(request, internal);
    if (sessions.containsKey(previous) && sessions.get(previous).internal == internal)
      sessions.remove(previous);
    var session = new AdminSession(internal, generation, now);
    String key;
    if (internal) {
      key = UUID.randomUUID().toString();
      cookie(response, INTERNAL, key);
    } else {
      if (request.getSession(false) != null) request.changeSessionId();
      var http = request.getSession();
      http.setMaxInactiveInterval(generation == 0 ? 120 : 600);
      key = http.getId();
    }
    sessions.put(key, session);
    request.setAttribute(ATTRIBUTE, session);
    return session;
  }

  synchronized void issue(AdminSession session, AdminSession.Challenge challenge) {
    var now = clock.instant();
    require(
        session.hasChallenge(now)
            || sessions.values().stream()
                    .filter(s -> s.hasChallenge(now) && s.internal == session.internal)
                    .count()
                < (session.internal ? 4 : 60));
    session.issue(challenge);
  }

  void login(
      HttpServletRequest request,
      HttpServletResponse response,
      long generation,
      Authentication authentication) {
    open(request, response, false, generation);
    var context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(authentication);
    contexts.saveContext(context, request, response);
  }

  void restore(HttpServletRequest request) {
    var context = contexts.loadDeferredContext(request).get();
    var authentication = context.getAuthentication();
    require(
        authentication instanceof WebAuthnAuthentication
            && authentication.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN")));
    SecurityContextHolder.setContext(context);
  }

  synchronized void close(
      HttpServletRequest request, HttpServletResponse response, boolean internal) {
    sessions.remove(id(request, internal));
    if (!internal && request.getSession(false) != null) request.getSession(false).invalidate();
    cookie(response, internal ? INTERNAL : "__Host-admin", "");
  }

  private static void cookie(HttpServletResponse response, String name, String value) {
    var builder =
        ResponseCookie.from(name, value).secure(true).httpOnly(true).sameSite("Strict").path("/");
    if (value.isEmpty()) builder.maxAge(0);
    response.addHeader(HttpHeaders.SET_COOKIE, builder.build().toString());
  }
}
