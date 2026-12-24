package com.haroya.road.common.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.UnsynchronizedAppenderBase;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.logback.StructuredLogEncoder;

public final class LogOutput extends UnsynchronizedAppenderBase<ILoggingEvent> {
  public static final Set<String> METHODS =
      Set.of("HEAD", "GET", "PUT", "POST", "DELETE", "PATCH", "OPTIONS", "TRACE", "CONNECT");
  public static final Set<String> EXPECTED_503 =
      Set.of(
          "apple_unavailable",
          "season_unavailable",
          "odpt_unavailable",
          "upload_busy",
          "photo_storage_unavailable");
  public static final Set<String> CODES =
      Set.of(
          "apple_unavailable",
          "apple_limit",
          "forbidden",
          "not_found",
          "block_target",
          "report_target",
          "report_reason",
          "thread",
          "location",
          "body_length",
          "cooldown",
          "alight",
          "text",
          "photo",
          "upload_busy",
          "push_token",
          "push_limit",
          "suspended",
          "photo_storage_unavailable",
          "body_unreadable",
          "request_id",
          "report_note",
          "block_page",
          "invalid_card",
          "odpt_unavailable",
          "record",
          "type_id",
          "taken_at",
          "already_submitted",
          "daily_limit",
          "challenge_limit",
          "invalid_attestation",
          "invalid_assertion",
          "observed_ticket",
          "observed_request",
          "observed_key",
          "observed_limit",
          "observed_piece",
          "feed_pass",
          "station",
          "stations",
          "since",
          "category",
          "season_unavailable",
          "record_private",
          "month",
          "month_closed",
          "value",
          "completed_quests",
          "not_participating",
          "winter_closed",
          "winter_event",
          "card_action",
          "winter_count",
          "nickname_control",
          "nickname_length",
          "nickname_taken",
          "rename_cooldown",
          "unauthorized",
          "too_large",
          "type_mismatch",
          "missing_parameter",
          "missing_part",
          "unsupported_media_type",
          "method_not_allowed",
          "internal_error",
          "other",
          "http_4xx",
          "http_5xx");

  public interface Scope extends AutoCloseable {
    @Override
    void close();
  }

  public static final class RequestId {
    private final String value = "r_" + UUID.randomUUID().toString().replace("-", "");

    public String value() {
      return value;
    }

    public Scope bind() {
      return bindId(value);
    }
  }

  private static Scope bindId(String id) {
    var previous = MDC.getCopyOfContextMap();
    MDC.setContextMap(Map.of("request_id", id));
    return () -> restore(previous);
  }

  private static void restore(Map<String, String> previous) {
    if (previous == null) MDC.clear();
    else MDC.setContextMap(previous);
  }

  public interface Sql {
    int count();

    long totalMs();

    long maxMs();

    int maxAt();

    boolean batch();

    boolean slow();
  }

  public interface Routes {
    Set<String> patterns();
  }

  public interface HttpRequest {
    RequestId id();

    String method();

    String route();

    int status();

    Long durationMs();

    String size();

    boolean aborted();

    boolean slowHttp();

    Sql sql();

    String error();

    String fault();

    String site();

    List<String> frames();

    String level();
  }

  @Autowired
  void useRoutes(Routes routes) {
    filter.routes = routes;
  }

  public Consumer<HttpRequest> requests() {
    return request ->
        emit(Level.valueOf(request.level()), "http.request", event -> addRequest(event, request));
  }

  private static LoggingEventBuilder addRequest(LoggingEventBuilder event, HttpRequest request) {
    event =
        event
            .addKeyValue("request_id", request.id().value())
            .addKeyValue("method", request.method())
            .addKeyValue("route", request.route())
            .addKeyValue("status", request.status())
            .addKeyValue("response_size", request.size());
    if (request.durationMs() != null)
      event = event.addKeyValue("duration_ms", request.durationMs());
    if (request.aborted()) event = event.addKeyValue("aborted", true);
    if (request.slowHttp()) event = event.addKeyValue("slow_http", true);
    var sql = request.sql();
    if (sql == null) event = event.addKeyValue("sql_unknown", true);
    else {
      event =
          event
              .addKeyValue("sql_count", sql.count())
              .addKeyValue("sql_ms", sql.totalMs())
              .addKeyValue("sql_max_ms", sql.maxMs());
      if (sql.count() > 0) event = event.addKeyValue("sql_max_at", sql.maxAt());
      if (sql.batch()) event = event.addKeyValue("sql_batch", true);
      if (sql.slow()) event = event.addKeyValue("slow_sql", true);
    }
    if (request.error() != null) event = event.addKeyValue("error_code", request.error());
    if (request.fault() != null) {
      event = event.addKeyValue("fault", request.fault()).addKeyValue("site", request.site());
      if (!request.frames().isEmpty())
        event = event.addKeyValue("frames", String.join(",", request.frames()));
    }
    return event;
  }

  private final Map<String, Instant> next = new HashMap<>();
  private final AtomicBoolean ready = new AtomicBoolean();
  private volatile OutputFilter filter;

  public static LogOutput installed(boolean local) {
    return verify((LoggerContext) LoggerFactory.getILoggerFactory(), local);
  }

  static LogOutput verify(LoggerContext context, boolean local) {
    var root = context.getLogger(Logger.ROOT_LOGGER_NAME);
    var events = context.getLogger(LogFields.LOGGER);
    if (root.getLevel() != Level.WARN
        || events.getLevel() != Level.INFO
        || events.isAdditive()
        || !(root.getAppender("FRAMEWORK") instanceof LogOutput output)
        || !output.isStarted()
        || !(events.getAppender("CONSOLE") instanceof ConsoleAppender<?> console)
        || !console.isStarted()
        || !"System.out".equals(console.getTarget())
        || console.getEncoder().getClass()
            != (local ? PatternLayoutEncoder.class : StructuredLogEncoder.class)
        || !console.getEncoder().isStarted()
        || console.getCopyOfAttachedFiltersList().size() != 1
        || !(console.getCopyOfAttachedFiltersList().getFirst() instanceof OutputFilter filter)
        || !filter.isStarted()) {
      throw new IllegalStateException("Invalid log output");
    }
    for (String name :
        java.util.List.of(
            "org.hibernate.SQL",
            "org.hibernate.SQL_SLOW",
            "org.hibernate.orm.jdbc.bind",
            "org.hibernate.orm.jdbc.extract")) {
      if (context.getLogger(name).getEffectiveLevel() != Level.OFF)
        throw new IllegalStateException("SQL logging enabled");
    }
    for (var logger : context.getLoggerList()) {
      var appenders = logger.iteratorForAppenders();
      while (appenders.hasNext()) {
        var appender = appenders.next();
        if (!((logger == root && appender == output)
            || (logger == events && console.equals(appender))))
          throw new IllegalStateException("Unexpected appender");
      }
    }
    output.filter = filter;
    return output;
  }

  public static Consumer<Throwable> startupFailures() {
    return failure -> {
      var root =
          ((LoggerContext) LoggerFactory.getILoggerFactory()).getLogger(Logger.ROOT_LOGGER_NAME);
      if (root.getAppender("FRAMEWORK") instanceof LogOutput output) output.startupFailure(failure);
    };
  }

  void startupFailure(Throwable failure) {
    var classified = StartupFailure.classify(failure);
    emit(
        Level.ERROR,
        "app.failed",
        event ->
            event
                .addKeyValue("reason", classified.reason())
                .addKeyValue("detail", classified.detail()));
  }

  public void ready() {
    if (ready.compareAndSet(false, true)) emit(Level.INFO, "app.ready", UnaryOperator.identity());
  }

  @Override
  protected void append(ILoggingEvent event) {
    var level = event.getLevel();
    if (level != Level.WARN && level != Level.ERROR) return;
    String logger = event.getLoggerName();
    String source =
        LogFields.SOURCES.stream()
            .filter(p -> p.equals(logger) || logger.startsWith(p + "."))
            .findFirst()
            .orElse("other");
    if (!claim(source + level, event.getInstant())) return;
    var cause = event.getThrowableProxy();
    String exception =
        cause == null
            ? "none"
            : LogFields.EXCEPTIONS.contains(cause.getClassName()) ? cause.getClassName() : "other";
    emit(
        level,
        level == Level.WARN ? "framework.warn" : "framework.error",
        builder -> {
          builder = builder.addKeyValue("source", source).addKeyValue("exception", exception);
          String site = location(cause);
          return site == null ? builder : builder.addKeyValue("site", site);
        });
  }

  private static String location(IThrowableProxy cause) {
    if (cause == null) return null;
    for (var frame : cause.getStackTraceElementProxyArray()) {
      var element = frame.getStackTraceElement();
      if (element.getClassName().startsWith(LogFields.ROOT)) {
        String site =
            element.getClassName().substring(LogFields.ROOT.length())
                + "#"
                + element.getMethodName()
                + ":"
                + element.getLineNumber();
        return LogFields.site(site) ? site : null;
      }
    }
    return null;
  }

  private synchronized boolean claim(String key, Instant now) {
    if (now.isBefore(next.getOrDefault(key, Instant.MIN))) return false;
    next.put(key, now.plusSeconds(60));
    return true;
  }

  private void emit(Level level, String name, UnaryOperator<LoggingEventBuilder> fields) {
    var previous = MDC.getCopyOfContextMap();
    try {
      MDC.clear();
      var logger = ((LoggerContext) getContext()).getLogger(LogFields.LOGGER);
      var event = base(logger, level);
      fields.apply(event).log(name);
      health(logger);
    } finally {
      restore(previous);
    }
  }

  private static LoggingEventBuilder base(Logger logger, Level level) {
    return logger
        .atLevel(org.slf4j.event.Level.valueOf(level.toString()))
        .addKeyValue("v", 1)
        .addKeyValue("release", LogFields.RELEASE);
  }

  private void health(Logger logger) {
    if (filter == null) return;
    long count = filter.drain();
    if (count > 0) base(logger, Level.WARN).addKeyValue("rejected", count).log("log.health");
  }
}
