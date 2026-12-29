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
      case "http.request" -> request(level, fields);
      case "app.failed" -> level.equals("ERROR") && StartupFailure.valid(fields);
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

  private static final Pattern REQUEST_ID =
      Pattern.compile("r_[0-9a-f]{12}4[0-9a-f]{3}[89ab][0-9a-f]{15}");
  private static final Pattern ROUTE = Pattern.compile("UNMATCHED|/[a-zA-Z0-9/_{}.-]{1,159}");
  private static final Set<String> SIZES =
      Set.of("empty", "1B-1KiB", "1-16KiB", "16-256KiB", "256KiB-1MiB", "gt1MiB", "unknown");
  private static final Set<String> FAULTS =
      Set.of("db_constraint", "db_connection", "db_timeout", "decode", "internal");
  private static final Set<String> REQUEST_FIELDS =
      Set.of(
          "v",
          "release",
          "request_id",
          "route",
          "method",
          "status",
          "duration_ms",
          "response_size",
          "aborted",
          "sql_count",
          "sql_ms",
          "sql_max_ms",
          "sql_max_at",
          "sql_batch",
          "sql_unknown",
          "slow_http",
          "slow_sql",
          "error_code",
          "fault",
          "site",
          "frames");
  private static final Set<String> FLAGS =
      Set.of("aborted", "slow_http", "slow_sql", "sql_unknown", "sql_batch");
  private static final Set<String> SQL_FIELDS =
      Set.of("sql_count", "sql_ms", "sql_max_ms", "sql_max_at", "sql_batch", "slow_sql");
  private static final long MAX_MS = Long.MAX_VALUE / 1_000_000;

  private static boolean request(String level, Map<String, Object> f) {
    if (!REQUEST_FIELDS.containsAll(f.keySet())
        || !(f.get("request_id") instanceof String id)
        || !REQUEST_ID.matcher(id).matches()
        || !(f.get("method") instanceof String method)
        || !(RequestValues.METHODS.contains(method) || method.equals("OTHER"))
        || !(f.get("route") instanceof String route)
        || !ROUTE.matcher(route).matches()
        || !(f.get("status") instanceof Integer status)
        || status < 100
        || status > 599
        || !(f.get("response_size") instanceof String size)
        || !SIZES.contains(size)) return false;
    for (String flag : FLAGS)
      if (f.containsKey(flag) && !Boolean.TRUE.equals(f.get(flag))) return false;
    if (f.containsKey("duration_ms")
        && (!(f.get("duration_ms") instanceof Long ms) || ms < 0 || ms > MAX_MS)) return false;
    if (!sql(f)) return false;
    Object code = f.get("error_code");
    if (status >= 400
        ? !(code instanceof String text && RequestValues.CODES.contains(text))
        : code != null) return false;
    boolean expected = status == 503 && RequestValues.EXPECTED_503.contains(code);
    if (f.containsKey("fault")) return level.equals("ERROR") && !expected && fault(f);
    if ((status >= 500 && !expected) || f.containsKey("site") || f.containsKey("frames"))
      return false;
    boolean warn =
        !f.containsKey("aborted")
            && (expected || f.containsKey("slow_http") || f.containsKey("slow_sql"));
    return level.equals(warn ? "WARN" : "INFO");
  }

  private static boolean sql(Map<String, Object> f) {
    if (f.containsKey("sql_unknown")) return java.util.Collections.disjoint(SQL_FIELDS, f.keySet());
    if (!(f.get("sql_count") instanceof Integer count)
        || count < 0
        || !(f.get("sql_ms") instanceof Long total)
        || total < 0
        || total > MAX_MS
        || !(f.get("sql_max_ms") instanceof Long max)
        || max < 0
        || max > total
        || (max >= 100) != f.containsKey("slow_sql")) return false;
    if (count == 0)
      return total == 0 && !f.containsKey("sql_max_at") && !f.containsKey("sql_batch");
    return f.get("sql_max_at") instanceof Integer at && at > 0 && at <= count;
  }

  private static boolean fault(Map<String, Object> f) {
    if (!(f.get("fault") instanceof String kind)
        || !FAULTS.contains(kind)
        || !(f.get("site") instanceof String location)
        || !(location.equals("unknown") || site(location))) return false;
    if (!f.containsKey("frames")) return true;
    if (!(f.get("frames") instanceof String frames) || frames.length() > 497) return false;
    String[] parts = frames.split(",", -1);
    return parts.length <= 2 && Arrays.stream(parts).allMatch(LogFields::site);
  }
}
