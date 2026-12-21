package com.haroya.road.common.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.ConsoleAppender;
import com.haroya.road.support.OutputInspection;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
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
  void blocksOtherAppendersOrMissingFilter() throws Exception {
    configure(false);
    assertThatThrownBy(() -> LogOutput.verify(context, true))
        .isInstanceOf(IllegalStateException.class);
    var sql = context.getLogger("org.hibernate.SQL");
    sql.setLevel(Level.DEBUG);
    assertThatThrownBy(() -> LogOutput.verify(context, false))
        .isInstanceOf(IllegalStateException.class);
    sql.setLevel(Level.OFF);
    var extra = context.getLogger("bypass");
    extra.addAppender(console);
    assertThatThrownBy(() -> LogOutput.verify(context, false))
        .isInstanceOf(IllegalStateException.class);
    extra.detachAppender(console);
    console.clearAllFilters();
    assertThatThrownBy(() -> LogOutput.verify(context, false))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void rejectionCountsAreReportedAtMostOncePerMinute() throws Exception {
    configure(false);
    var filter = (OutputFilter) console.getCopyOfAttachedFiltersList().getFirst();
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
  void dropsContaminatedEventsAsAWhole() throws Exception {
    configure(false);
    var filter = (OutputFilter) console.getCopyOfAttachedFiltersList().getFirst();
    var changes =
        List.<java.util.function.Consumer<LoggingEvent>>of(
            e -> e.setLoggerName("untrusted"),
            e -> e.setArgumentArray(new Object[] {"x"}),
            e -> e.setMDCPropertyMap(Map.of("x", "y")),
            e -> e.addMarker(MarkerFactory.getMarker("x")),
            e -> e.setThrowableProxy(new ThrowableProxy(new Exception())),
            e -> e.addKeyValuePair(new KeyValuePair("v", 1)),
            e -> e.addKeyValuePair(new KeyValuePair("extra", "value")),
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
    assertThat(bytes.size()).isZero();
    assertThat(filter.rejected()).isEqualTo(changes.size() + 2);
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
