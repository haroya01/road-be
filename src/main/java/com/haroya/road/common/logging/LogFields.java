package com.haroya.road.common.logging;

import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class LogFields {
  static final String LOGGER = "road.events";
  static final String RELEASE = "unknown";
  static final String JDBC = "org.hibernate.orm.jdbc.error";
  static final Set<String> SOURCES =
      Set.of(
          "org.springframework",
          "org.apache.tomcat",
          "org.apache.catalina",
          "com.zaxxer.hikari",
          JDBC);
  static final Set<String> EXCEPTIONS =
      Set.of(
          "java.lang.IllegalStateException",
          "java.lang.IllegalArgumentException",
          "java.lang.NullPointerException",
          "java.sql.SQLException",
          "java.sql.SQLIntegrityConstraintViolationException",
          "java.sql.SQLTransientConnectionException",
          "java.net.SocketTimeoutException",
          "java.io.IOException",
          "org.hibernate.exception.ConstraintViolationException",
          "org.springframework.dao.DataIntegrityViolationException");
  static final String ROOT = "com.haroya.road.";
  private static final Pattern SITE =
      Pattern.compile("([a-zA-Z0-9.$_]{1,160})#([a-zA-Z0-9$_]{1,80}):[1-9][0-9]{0,5}");

  private LogFields() {}

  static boolean site(String value) {
    var match = SITE.matcher(value);
    if (!match.matches()) return false;
    try {
      var type = Class.forName(ROOT + match.group(1), false, LogFields.class.getClassLoader());
      return Arrays.stream(type.getDeclaredMethods())
          .anyMatch(m -> m.getName().equals(match.group(2)));
    } catch (ClassNotFoundException | LinkageError | SecurityException ignored) {
      return false;
    }
  }

  static boolean valid(String name, String level, Map<String, Object> fields) {
    if (!Integer.valueOf(1).equals(fields.get("v")) || !RELEASE.equals(fields.get("release")))
      return false;
    return switch (name) {
      case "app.ready" -> level.equals("INFO") && fields.size() == 2;
      case "log.health" ->
          level.equals("WARN")
              && fields.size() == 3
              && fields.get("rejected") instanceof Long count
              && count > 0;
      case "framework.warn", "framework.error" ->
          (name.equals("framework.warn") ? level.equals("WARN") : level.equals("ERROR"))
              && fields.get("source") instanceof String source
              && (SOURCES.contains(source) || source.equals("other"))
              && fields.get("exception") instanceof String exception
              && (EXCEPTIONS.contains(exception)
                  || exception.equals("none")
                  || exception.equals("other"))
              && (fields.size() == 4
                  || (fields.size() == 5
                      && !exception.equals("none")
                      && fields.get("site") instanceof String location
                      && site(location)));
      default -> false;
    };
  }
}
