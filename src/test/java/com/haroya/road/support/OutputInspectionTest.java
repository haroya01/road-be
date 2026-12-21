package com.haroya.road.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OutputInspectionTest {
  private static final String READY =
      """
      {"@timestamp":"2026-12-20T10:00:00Z","event":"app.ready","v":1,"release":"unknown","level":"INFO"}""";

  @Test
  void acceptsCompleteLinesAndFlushesBothStreams() {
    var check = new OutputInspection();
    check.accept(false, READY.substring(0, 10));
    check.accept(true, "warning\r\n");
    check.accept(false, READY.substring(10));
    check.accept(true, "end");
    check.finish(true, false);
    assertThat(check.lines()).isEqualTo(3);
    assertThat(check.violations()).isEmpty();
  }

  @Test
  void detectsFragmentsAndMissingSignals() {
    var check = new OutputInspection();
    check.accept(true, "normal\nBea");
    check.accept(false, "normal\n");
    check.accept(true, "rer value");
    check.finish(true, true);
    assertThat(check.violations()).containsKeys("bearer", "missing-ready", "missing-jdbc-warning");
  }

  @Test
  void boundsLongLinesAndResumes() {
    var check = new OutputInspection();
    check.accept(false, "a".repeat(8192));
    check.accept(false, "\n" + "a".repeat(8193) + "\nDuplicate entry");
    check.finish(false, false);
    assertThat(check.violations())
        .containsEntry("long-line", 1)
        .containsEntry("duplicate-entry", 1);
  }

  @ParameterizedTest(name = "{index}")
  @ValueSource(
      strings = {
        "Bearer value",
        "BEARER\tvalue",
        "acl:consumerKey",
        "jdbc:mysql://host",
        "Duplicate entry",
        "Using generated security password: sample",
        "private-note",
        "note-spam",
        "note-abuse",
        "GPS!",
        "test-only",
        "log/표식+",
        "log\\/표식+",
        "log%2F%ED%91%9C%EC%8B%9D%2B",
        "log%2f%ed%91%9c%ec%8b%9d%2b",
        "log%2f%ED%91%9c%EC%8B%9D%2b",
        "bG9nL-2RnOyLnSs",
        "bG9nL+2RnOyLnSs=",
        "log\\u002f\\ud45c\\uc2dd+",
        "{\"\\u0042earer value\":1}"
      })
  void rejectsLeak(String input) {
    var check = new OutputInspection();
    check.accept(true, input);
    check.finish(false, false);
    assertThat(check.violations().keySet()).anyMatch(name -> !name.equals("schema"));
  }

  @Test
  void checksFrameworkFieldsAndHealth() {
    String warn =
        READY
            .replace("app.ready", "framework.warn")
            .replace("INFO", "WARN")
            .replace("}", ",\"source\":\"org.hibernate.orm.jdbc.error\",\"exception\":\"none\"}");
    String withSite =
        warn.replace("none", "java.sql.SQLException")
            .replace("}", ",\"site\":\"RoadApplication#start:16\"}");
    for (var invalid :
        List.of(
            warn.replace("none", "java.lang.HiddenException"),
            warn.replace("none", "org.example.FakeException"),
            warn.replace("}", ",\"site\":\"Fake#send:12\"}"),
            withSite.replace("}", ",\"thread_name\":\"hidden\"}"),
            warn.replace("jdbc.error", "jdbc.error.bad"))) {
      var check = new OutputInspection();
      check.accept(false, invalid);
      check.finish(false, false);
      assertThat(check.violations()).containsKey("schema");
    }
    var check = new OutputInspection();
    check.accept(
        false,
        withSite
            + "\n"
            + READY
                .replace("app.ready", "log.health")
                .replace("INFO", "WARN")
                .replace("}", ",\"rejected\":1}"));
    check.finish(false, true);
    assertThat(check.violations()).containsOnlyKeys("rejected");
  }

  @Test
  void rejectsInvalidJsonSchema() {
    for (String line :
        List.of(
            READY + "{}",
            READY.replace("1,", "1.0,"),
            READY.replace("unknown", "private-note"),
            READY.replace("INFO", "ERROR"),
            READY.replace("app.ready", "other"),
            READY.replace("}", ",\"v\":1}"),
            READY.replace("}", ",\"mdc\":1}"),
            READY.replace("2026", "bad"),
            "{broken")) {
      var check = new OutputInspection();
      check.accept(false, line);
      check.finish(false, false);
      assertThat(check.violations()).containsKey("schema");
    }
  }
}
