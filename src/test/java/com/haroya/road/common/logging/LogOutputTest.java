package com.haroya.road.common.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.filter.ThresholdFilter;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.read.ListAppender;
import com.haroya.road.support.OutputInspection;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.slf4j.MarkerFactory;
import org.slf4j.event.KeyValuePair;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.core.env.Environment;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

class LogOutputTest {
  final LoggerContext context = new LoggerContext();
  final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
  final Logger root = context.getLogger("ROOT");
  final Logger events = context.getLogger("road.events");
  ConsoleAppender<ILoggingEvent> console;
  LogOutput output;
  OutputFilter filter;

  void configure(boolean local) throws Exception {
    var env = new StandardEnvironment();
    if (local) env.setActiveProfiles("local");
    var props =
        new YamlPropertySourceLoader().load("app", new ClassPathResource("application.yml"));
    props.forEach(env.getPropertySources()::addLast);
    context.putObject(Environment.class.getName(), env);
    context.setMDCAdapter(MDC.getMDCAdapter());
    context.start();
    var ctor =
        Class.forName("org.springframework.boot.logging.logback.SpringBootJoranConfigurator")
            .asSubclass(JoranConfigurator.class)
            .getDeclaredConstructor(LoggingInitializationContext.class);
    ctor.setAccessible(true);
    var config = ctor.newInstance(new LoggingInitializationContext(env));
    config.setContext(context);
    config.doConfigure(new ClassPathResource("logback-spring.xml").getURL());
    console = (ConsoleAppender<ILoggingEvent>) events.getAppender("CONSOLE");
    console.setOutputStream(bytes);
    output = LogOutput.verify(context, local);
    filter = (OutputFilter) console.getCopyOfAttachedFiltersList().getFirst();
  }

  @Test
  void configuresWithoutWarningsAndDisablesSql() throws Exception {
    configure(false);
    assertThat(context.getStatusManager().getCopyOfStatusList())
        .allMatch(status -> status.getLevel() == 0);
    for (var name :
        List.of(
            "org.hibernate.SQL",
            "org.hibernate.SQL_SLOW",
            "org.hibernate.orm.jdbc.bind",
            "org.hibernate.orm.jdbc.extract")) {
      assertThat(context.getLogger(name).getLevel()).isEqualTo(Level.OFF);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void startupUsesOnlyClassifiedFields(boolean local) throws Exception {
    configure(local);
    String raw = "private-message jdbc:mysql://internal.invalid password=hidden";
    output.startupFailure(
        new IllegalStateException(raw, new IllegalArgumentException("MARK_PEPPER is required")));
    output.startupFailure(new IllegalStateException(raw, new SQLException(raw, "08001")));
    var failure =
        org.mockito.Mockito.mock(org.flywaydb.core.internal.exception.FlywayMigrateException.class);
    var migration = org.mockito.Mockito.mock(org.flywaydb.core.api.MigrationInfo.class);
    org.mockito.Mockito.when(failure.getMigration()).thenReturn(migration);
    org.mockito.Mockito.when(migration.getVersion())
        .thenReturn(org.flywaydb.core.api.MigrationVersion.fromVersion("42"));
    output.startupFailure(failure);
    output.startupFailure(new org.springframework.boot.web.server.PortInUseException(12345));
    output.startupFailure(new IllegalArgumentException(raw));
    output.startupFailure(new LinkageError(raw));
    assertThat(lines())
        .hasSize(6)
        .allSatisfy(
            line ->
                assertThat(line)
                    .contains("app.failed")
                    .doesNotContain(
                        "private-message", "internal.invalid", "password", "hidden", "12345"));
    assertThat(lines().get(0)).contains("configuration", "MARK_PEPPER");
    assertThat(lines().get(1)).contains("db_connection");
    assertThat(lines().get(2)).contains("migration", "V42");
    assertThat(lines().get(3)).contains("port_in_use");
    assertThat(lines().get(4)).contains("java.lang.IllegalArgumentException");
    assertThat(lines().get(5)).contains("java.lang.LinkageError");
    assertThat(
            LogFields.valid(
                "app.failed",
                "ERROR",
                Map.of(
                    "v", 1, "release", "unknown", "reason", "configuration", "detail", "hidden")))
        .isFalse();
  }

  @AfterEach
  void close() {
    context.stop();
  }

  List<String> lines() {
    return bytes.toString(StandardCharsets.UTF_8).lines().toList();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void keepsOnlyFixedFieldsAndRestoresContext(boolean local) throws Exception {
    configure(local);
    var jdbc = context.getLogger("org.hibernate.orm.jdbc.error.hiddenLogger");
    var failure = new IllegalStateException("hiddenFailure", new RuntimeException("hiddenCause"));
    var marker = MarkerFactory.getMarker("hiddenTag");
    try (var ignored = MDC.putCloseable("hiddenKey", "hiddenContext")) {
      output.ready();
      output.ready();
      jdbc.atWarn()
          .addMarker(marker)
          .addKeyValue("hiddenPair", "hiddenValue")
          .setCause(failure)
          .log("hiddenMessage {}", "hiddenArg");
      jdbc.warn("hiddenRepeat");
      jdbc.error("hiddenError");
      context
          .getLogger("org.springframeworkx.hidden")
          .error("hidden", new UnsupportedOperationException("hidden"));
      context.getLogger("unknown").error("hidden");
      assertThat(MDC.get("hiddenKey")).isEqualTo("hiddenContext");
    }
    assertThat(lines()).hasSize(4).noneMatch(s -> s.contains("hidden"));
    assertThat(lines().get(0)).contains("app.ready");
    assertThat(lines().get(1))
        .contains(
            "framework.warn",
            "org.hibernate.orm.jdbc.error",
            "java.lang.IllegalStateException",
            "LogOutputTest#keepsOnlyFixedFieldsAndRestoresContext:");
    assertThat(lines().get(2)).contains("framework.error", "none").doesNotContain("site");
    assertThat(lines().get(3)).contains("other").doesNotContain("UnsupportedOperationException");
    if (local) {
      assertThat(lines().getFirst())
          .matches("@timestamp=\\S+ level=INFO event=app.ready v=1 release=unknown");
      assertThat(lines().get(1)).contains("source=org.hibernate.orm.jdbc.error");
    } else {
      var check = new OutputInspection();
      check.accept(false, bytes.toString(StandardCharsets.UTF_8));
      check.finish(true, true);
      assertThat(check.violations()).isEmpty();
      assertThat(JsonMapper.builder().build().readTree(lines().get(3)).get("exception").asString())
          .isEqualTo("other");
    }
  }

  @Test
  void limitsPerSourceAndLevelAtSixtySeconds() throws Exception {
    configure(false);
    var logger = context.getLogger("org.springframework.web");
    var warn = new LoggingEvent("f", logger, Level.WARN, "x", null, null);
    warn.setTimeStamp(1000);
    IntStream.range(0, 32).parallel().forEach(i -> output.doAppend(warn));
    warn.setTimeStamp(60999);
    output.doAppend(warn);
    assertThat(lines()).hasSize(1);
    warn.setTimeStamp(61000);
    output.doAppend(warn);
    output.doAppend(new LoggingEvent("f", logger, Level.INFO, "x", null, null));
    context.getLogger("com.zaxxer.hikari").warn("x");
    assertThat(lines()).hasSize(3);
  }

  @Test
  void ignoresForgedLocations() throws Exception {
    configure(false);
    var ex = new RuntimeException("hidden");
    ex.setStackTrace(
        new StackTraceElement[] {
          new StackTraceElement(getClass().getName(), "hidden", "hidden", 1)
        });
    root.warn("hidden", ex);
    assertThat(lines()).singleElement().asString().doesNotContain("site", "hidden");
  }

  @Test
  void keepsTheFailureTypeWhenTheStackHasNoApplicationCode() throws Exception {
    configure(false);
    var failure = new SQLException("hidden");
    failure.setStackTrace(
        new StackTraceElement[] {
          new StackTraceElement("java.sql.DriverManager", "getConnection", "DriverManager.java", 1)
        });
    context.getLogger("com.zaxxer.hikari").error("hidden", failure);
    assertThat(lines())
        .singleElement()
        .asString()
        .contains("framework.error", "java.sql.SQLException", "com.zaxxer.hikari")
        .doesNotContain("site", "hidden", "DriverManager");
  }

  @Test
  void usesOnlyTheFirstApplicationFrameAfterLibraryFrames() throws Exception {
    configure(false);
    var failure = assertThrows(NumberFormatException.class, this::parseInvalidNumber);
    root.error("hidden", failure);
    assertThat(lines())
        .singleElement()
        .asString()
        .contains("LogOutputTest#parseInvalidNumber:")
        .doesNotContain("java.lang.Integer", "usesOnlyTheFirstApplicationFrame", "hidden", ".java");
  }

  private int parseInvalidNumber() {
    return Integer.parseInt("hidden");
  }

  @Test
  void rejectsWrongProfileOrEnabledSql() throws Exception {
    configure(false);
    assertThatThrownBy(() -> LogOutput.verify(context, true))
        .isInstanceOf(IllegalStateException.class);
    var sql = context.getLogger("org.hibernate.SQL");
    sql.setLevel(Level.DEBUG);
    assertThatThrownBy(() -> LogOutput.verify(context, false))
        .isInstanceOf(IllegalStateException.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"ROOT", "road.events", "org.hibernate"})
  void rejectsAdditionalAppendersThatWouldReceiveUnfilteredEvents(String name) throws Exception {
    configure(false);
    var bypass = new ListAppender<ILoggingEvent>();
    bypass.start();
    context.getLogger(name).addAppender(bypass);
    assertThatThrownBy(() -> LogOutput.verify(context, false))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Unexpected appender");
  }

  @ParameterizedTest
  @ValueSource(strings = {"ROOT", "road.events"})
  void rejectsRoutesThatSilenceWarningsOrReadiness(String name) throws Exception {
    configure(false);
    context.getLogger(name).setLevel(Level.ERROR);
    assertInvalidOutput();
  }

  @ParameterizedTest
  @ValueSource(strings = {"ROOT", "road.events"})
  void requiresBothTheFrameworkConverterAndTheConsole(String name) throws Exception {
    configure(false);
    context.getLogger(name).detachAndStopAllAppenders();
    assertInvalidOutput();
  }

  @Test
  void rejectsPropagationBackToTheFrameworkConverter() throws Exception {
    configure(false);
    events.setAdditive(true);
    assertInvalidOutput();
  }

  @Test
  void rejectsStderrAsTheConsoleTarget() throws Exception {
    configure(false);
    console.setTarget("System.err");
    assertInvalidOutput();
  }

  @Test
  void requiresTheOutputFilterEvenWithAThresholdFilter() throws Exception {
    configure(false);
    console.clearAllFilters();
    assertInvalidOutput();
    var threshold = new ThresholdFilter();
    threshold.setLevel("WARN");
    threshold.start();
    console.addFilter(threshold);
    assertInvalidOutput();
  }

  private void assertInvalidOutput() {
    assertThatThrownBy(() -> LogOutput.verify(context, false))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Invalid log output");
  }

  @Test
  void rejectionCountsAreReportedAtMostOncePerMinute() throws Exception {
    configure(false);
    var invalid = event(Level.INFO, "unknown");
    invalid.setTimeStamp(1000);
    filter.decide(invalid);
    assertThat(filter.drain()).isOne();
    invalid.setTimeStamp(60999);
    filter.decide(invalid);
    assertThat(filter.drain()).isZero();
    invalid.setTimeStamp(61000);
    filter.decide(invalid);
    assertThat(filter.drain()).isEqualTo(2);
  }

  @Test
  void healthRequiresAWarnWithOnlyAPositiveRejectionCount() throws Exception {
    configure(false);
    console.doAppend(event(Level.WARN, "log.health"));
    var wrongLevel = event(Level.INFO, "log.health");
    wrongLevel.addKeyValuePair(new KeyValuePair("rejected", 1L));
    console.doAppend(wrongLevel);
    for (var count : List.of(0L, -1L, "1")) {
      var invalid = event(Level.WARN, "log.health");
      invalid.addKeyValuePair(new KeyValuePair("rejected", count));
      console.doAppend(invalid);
    }
    var details = event(Level.WARN, "log.health");
    details.addKeyValuePair(new KeyValuePair("rejected", 1L));
    details.addKeyValuePair(new KeyValuePair("message", "hidden"));
    console.doAppend(details);
    assertThat(filter.rejected()).isEqualTo(6);
    assertThat(lines()).isEmpty();
    output.ready();
    var summary = JsonMapper.builder().build().readTree(lines().getLast());
    assertThat(summary.get("event").asString()).isEqualTo("log.health");
    assertThat(summary.get("rejected").longValue()).isEqualTo(6);
  }

  @Test
  void rejectsIncompleteAndMislabeledFrameworkEvents() throws Exception {
    configure(false);
    var warning = event(Level.WARN, "framework.warn");
    warning.addKeyValuePair(new KeyValuePair("source", "org.springframework"));
    console.doAppend(warning);
    var error = event(Level.ERROR, "framework.error");
    error.addKeyValuePair(new KeyValuePair("exception", "none"));
    console.doAppend(error);
    console.doAppend(frameworkEvent(Level.ERROR, "framework.warn"));
    console.doAppend(frameworkEvent(Level.WARN, "framework.error"));
    assertThat(lines()).isEmpty();
    assertThat(filter.rejected()).isEqualTo(4);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "RoadApplication#start:0",
        "RoadApplication#start:-1",
        "RoadApplication#start:16\nextra",
        "legacy.RemovedService#run:42"
      })
  void dropsTheWholeEventWhenItsSiteCannotBeVerified(String site) throws Exception {
    configure(false);
    var error = frameworkEvent(Level.ERROR, "framework.error");
    error.addKeyValuePair(new KeyValuePair("site", site));
    console.doAppend(error);
    assertThat(lines()).isEmpty();
    assertThat(filter.rejected()).isOne();
  }

  @Test
  void rejectsUnexpectedFieldsEvenWhenTheOtherFieldsAreValid() throws Exception {
    configure(false);
    var error = frameworkEvent(Level.ERROR, "framework.error");
    error.addKeyValuePair(new KeyValuePair("message", "hidden"));
    console.doAppend(error);
    var withSite = frameworkEvent(Level.ERROR, "framework.error");
    withSite.addKeyValuePair(new KeyValuePair("site", "RoadApplication#start:16"));
    withSite.addKeyValuePair(new KeyValuePair("thread_name", "hidden"));
    console.doAppend(withSite);
    assertThat(lines()).isEmpty();
    assertThat(filter.rejected()).isEqualTo(2);
  }

  private LoggingEvent frameworkEvent(Level level, String name) {
    var e = event(level, name);
    e.addKeyValuePair(new KeyValuePair("source", "org.springframework"));
    e.addKeyValuePair(new KeyValuePair("exception", "java.lang.IllegalStateException"));
    return e;
  }

  @Test
  void dropsContaminatedEventsAsAWhole() throws Exception {
    configure(false);
    var changes =
        List.<java.util.function.Consumer<LoggingEvent>>of(
            e -> e.setLoggerName("untrusted"),
            e -> e.setArgumentArray(new Object[] {"x"}),
            e -> e.setMDCPropertyMap(Map.of("x", "y")),
            e -> e.addMarker(MarkerFactory.getMarker("x")),
            e -> e.setThrowableProxy(new ThrowableProxy(new Exception())),
            e -> e.addKeyValuePair(new KeyValuePair("v", 1)),
            e -> e.addKeyValuePair(new KeyValuePair("extra", "value")),
            e -> e.addKeyValuePair(new KeyValuePair("site", null)),
            e ->
                e.setKeyValuePairs(
                    List.of(new KeyValuePair("v", "1"), new KeyValuePair("release", "unknown"))),
            e ->
                e.setKeyValuePairs(
                    List.of(
                        new KeyValuePair("v", 1), new KeyValuePair("release", "1".repeat(100)))),
            e -> e.setKeyValuePairs(List.of()));
    for (var change : changes) {
      var e = event(Level.INFO, "app.ready");
      change.accept(e);
      console.doAppend(e);
    }
    console.doAppend(event(Level.WARN, "app.ready"));
    console.doAppend(event(Level.INFO, "not.registered"));
    events.warn("framework.warn");
    events.atWarn().addKeyValue("source", "other").log();
    assertThat(bytes.size()).isZero();
    assertThat(filter.rejected()).isEqualTo(changes.size() + 4);
    output.ready();
    assertThat(lines())
        .hasSize(2)
        .anyMatch(s -> s.contains("log.health") && s.contains("rejected"));
  }

  LoggingEvent event(Level level, String name) {
    var e = new LoggingEvent("f", events, level, name, null, null);
    e.addKeyValuePair(new KeyValuePair("v", 1));
    e.addKeyValuePair(new KeyValuePair("release", "unknown"));
    return e;
  }
}
