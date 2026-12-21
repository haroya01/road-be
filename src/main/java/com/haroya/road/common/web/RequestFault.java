package com.haroya.road.common.web;

import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import org.hibernate.exception.JDBCConnectionException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import tools.jackson.core.JacksonException;

record RequestFault(String kind, String site, List<String> frames) {
  private static final String ROOT = "com.haroya.road.";

  static RequestFault from(Throwable cause) {
    var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
    var sites = new ArrayList<String>();
    String kind = "internal";
    for (int i = 0; i < 4 && cause != null && seen.add(cause); i++, cause = cause.getCause()) {
      if (kind.equals("internal")) kind = classify(cause);
      for (var frame : cause.getStackTrace()) {
        if (sites.size() == 3) break;
        if (!frame.getClassName().startsWith(ROOT)
            || frame.getClassName().equals(RequestFilter.class.getName())
            || frame.getClassName().equals(ROOT + "config.RequestAccessLog")) continue;
        var site = location(frame);
        if (site != null && !sites.contains(site)) sites.add(site);
      }
    }
    return sites.isEmpty()
        ? new RequestFault(kind, "unknown", List.of())
        : new RequestFault(kind, sites.removeFirst(), List.copyOf(sites));
  }

  private static String classify(Throwable cause) {
    return switch (cause) {
      case SQLIntegrityConstraintViolationException e -> "db_constraint";
      case DataIntegrityViolationException e -> "db_constraint";
      case org.hibernate.exception.ConstraintViolationException e -> "db_constraint";
      case SQLTransientConnectionException e -> "db_connection";
      case SQLNonTransientConnectionException e -> "db_connection";
      case JDBCConnectionException e -> "db_connection";
      case SQLTimeoutException e -> "db_timeout";
      case QueryTimeoutException e -> "db_timeout";
      case JacksonException e -> "decode";
      default -> "internal";
    };
  }

  private static String location(StackTraceElement frame) {
    if (frame.getLineNumber() <= 0 || frame.getLineNumber() > 999999) return null;
    String name = frame.getClassName().substring(ROOT.length());
    String method = frame.getMethodName();
    if (!name.matches("[a-zA-Z0-9.$_]{1,160}") || !method.matches("[a-zA-Z0-9$_]{1,80}"))
      return null;
    try {
      var type = Class.forName(frame.getClassName(), false, RequestFault.class.getClassLoader());
      if (Arrays.stream(type.getDeclaredMethods()).anyMatch(m -> m.getName().equals(method)))
        return name + "#" + method + ":" + frame.getLineNumber();
    } catch (ClassNotFoundException | LinkageError | SecurityException ignored) {
      return null;
    }
    return null;
  }

  static final class Window {
    private final LinkedHashMap<String, Instant> next = new LinkedHashMap<>(128, 0.75f, true);

    synchronized boolean claim(RequestFault fault, Instant now) {
      String key = fault.kind() + ":" + fault.site();
      if (now.isBefore(next.getOrDefault(key, Instant.MIN))) return false;
      next.put(key, now.plusSeconds(60));
      if (next.size() > 128) next.pollFirstEntry();
      return true;
    }
  }
}
