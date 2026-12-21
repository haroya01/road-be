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
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.boot.logging.logback.StructuredLogEncoder;

public final class LogOutput extends UnsynchronizedAppenderBase<ILoggingEvent> {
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

  public void ready() {
    if (ready.compareAndSet(false, true)) emit(Level.INFO, "app.ready", null, null, null);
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
        source,
        exception,
        location(cause));
  }

  private static String location(IThrowableProxy cause) {
    if (cause == null || cause.getStackTraceElementProxyArray() == null) return null;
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

  private void emit(Level level, String name, String source, String exception, String site) {
    var previous = MDC.getCopyOfContextMap();
    try {
      MDC.clear();
      var logger = ((LoggerContext) getContext()).getLogger(LogFields.LOGGER);
      var event = base(logger, level);
      if (source != null)
        event = event.addKeyValue("source", source).addKeyValue("exception", exception);
      if (site != null) event = event.addKeyValue("site", site);
      event.log(name);
      health(logger);
    } finally {
      if (previous != null) MDC.setContextMap(previous);
      else MDC.clear();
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
