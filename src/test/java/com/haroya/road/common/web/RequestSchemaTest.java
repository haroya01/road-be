package com.haroya.road.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.core.spi.FilterReply;
import com.haroya.road.common.logging.EncodedEvent;
import com.haroya.road.common.logging.OutputFilter;
import com.haroya.road.common.logging.RequestValues;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.slf4j.event.KeyValuePair;
import tools.jackson.databind.json.JsonMapper;

class RequestSchemaTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static Map<String, Object> fields() {
    return new HashMap<>(
        Map.of(
            "v",
            1,
            "release",
            "unknown",
            "request_id",
            "r_0123456789ab4cde8fedcba987654321",
            "route",
            "UNMATCHED",
            "method",
            "OTHER",
            "status",
            200,
            "duration_ms",
            1L,
            "response_size",
            "1B-1KiB",
            "sql_unknown",
            true));
  }

  private static boolean allowed(String level, Map<String, Object> fields) {
    var event = new LoggingEvent();
    event.setLevel(Level.valueOf(level));
    event.setLoggerName("road.events");
    event.setMessage("http.request");
    event.setMDCPropertyMap(Map.of());
    fields.forEach((key, value) -> event.addKeyValuePair(new KeyValuePair(key, value)));
    return new OutputFilter().decide(event) == FilterReply.ACCEPT;
  }

  @Test
  void onlyClosedFieldsAndActualRoutesPass() {
    var original = fields();
    assertThat(allowed("INFO", original)).isTrue();
    assertThat(allowed("WARN", original)).isFalse();
    for (String key : original.keySet()) {
      if (key.equals("duration_ms")) continue;
      var copy = fields();
      copy.remove(key);
      assertThat(allowed("INFO", copy)).as(key).isFalse();
    }
    Map.<String, Object>ofEntries(
            Map.entry("request_id", "private-note"),
            Map.entry("route", "/api/people/private-note"),
            Map.entry("method", "custom"),
            Map.entry("status", 600),
            Map.entry("duration_ms", -1L),
            Map.entry("response_size", "1024"),
            Map.entry("sql_unknown", false),
            Map.entry("sql_count", 0),
            Map.entry("aborted", false),
            Map.entry("query", "private-note"),
            Map.entry("error_code", "other"),
            Map.entry("site", "unknown"),
            Map.entry("frames", "unknown"),
            Map.entry("slow_http", false))
        .forEach(
            (key, value) -> {
              var copy = fields();
              copy.put(key, value);
              assertThat(allowed("INFO", copy)).as(key).isFalse();
            });
    var forged = fields();
    forged.put("status", 400);
    forged.put("error_code", "private-note");
    assertThat(allowed("INFO", forged)).isFalse();
  }

  @Test
  void sqlCountsAndSlowFlagsMustAgree() {
    var fields = fields();
    fields.remove("sql_unknown");
    fields.putAll(
        Map.of(
            "sql_count",
            1,
            "sql_max_at",
            1,
            "sql_ms",
            100L,
            "sql_max_ms",
            100L,
            "slow_sql",
            true,
            "sql_batch",
            true));
    assertThat(allowed("WARN", fields)).isTrue();
    for (String key : List.of("sql_ms", "sql_max_ms", "sql_max_at", "sql_count", "slow_sql")) {
      var copy = new HashMap<>(fields);
      copy.remove(key);
      assertThat(allowed("WARN", copy)).as(key).isFalse();
    }
    Map.<String, Object>of(
            "sql_count", -1, "sql_max_at", 2, "sql_ms", 99L, "sql_max_ms", -1L, "slow_sql", false)
        .forEach(
            (key, value) -> {
              var copy = new HashMap<>(fields);
              copy.put(key, value);
              assertThat(allowed("WARN", copy)).as(key).isFalse();
            });
    fields.put("sql_count", 0);
    assertThat(allowed("WARN", fields)).isFalse();
  }

  @Test
  void validatesEncodedTypesAndLimitedStack() {
    var data =
        JSON.createObjectNode()
            .put("@timestamp", "2026-12-20T10:00:00Z")
            .put("level", "ERROR")
            .put("event", "http.request");
    fields().forEach((key, value) -> data.set(key, JSON.valueToTree(value)));
    String site = "common.web.RequestSchemaTest#fields:15";
    data.put("status", 500)
        .put("error_code", "internal_error")
        .put("fault", "internal")
        .put("site", "unknown")
        .put("frames", site + "," + site);
    assertThat(EncodedEvent.valid(data)).isTrue();
    for (String invalid : List.of("hidden", site + "," + site + "," + site, site + ",")) {
      assertThat(EncodedEvent.valid(data.deepCopy().put("frames", invalid))).isFalse();
    }
    for (String key :
        List.of("fault", "site", "duration_ms", "status", "sql_unknown", "error_code")) {
      assertThat(EncodedEvent.valid(data.deepCopy().put(key, "hidden"))).as(key).isFalse();
    }
    data.remove("fault");
    assertThat(EncodedEvent.valid(data)).isFalse();
  }

  @Test
  void fullInspectionRejectsMissingSqlInstrumentation() {
    var data =
        JSON.createObjectNode()
            .put("@timestamp", "2026-12-20T10:00:00Z")
            .put("level", "INFO")
            .put("event", "http.request");
    fields().forEach((key, value) -> data.set(key, JSON.valueToTree(value)));
    var inspection = new com.haroya.road.support.OutputInspection();
    inspection.accept(false, data.toString());
    inspection.finish(false, false);
    assertThat(inspection.violations()).containsOnlyKeys("sql-unknown");
  }

  @Test
  void rejectsWrongTypesAndOutOfRangeNumbers() {
    for (var change :
        List.of(
            Map.entry("duration_ms", Long.MAX_VALUE), Map.entry("duration_ms", 1),
            Map.entry("route", "/route?value"), Map.entry("status", 99),
            Map.entry("sql_unknown", 1), Map.entry("status", 400))) {
      var f = fields();
      f.put(change.getKey(), change.getValue());
      assertThat(allowed("INFO", f)).isFalse();
    }
    var empty = fields();
    empty.remove("sql_unknown");
    empty.putAll(Map.of("sql_count", 0, "sql_ms", 0L, "sql_max_ms", 0L));
    assertThat(allowed("INFO", empty)).isTrue();
    for (var change :
        List.of(
            Map.entry("sql_ms", 1L),
            Map.entry("sql_ms", -1L),
            Map.entry("sql_ms", Long.MAX_VALUE),
            Map.entry("sql_max_at", 1),
            Map.entry("sql_batch", true))) {
      var f = new HashMap<>(empty);
      f.put(change.getKey(), change.getValue());
      assertThat(allowed("INFO", f)).isFalse();
    }
    empty.put("sql_count", 1);
    empty.put("sql_max_at", 0);
    assertThat(allowed("INFO", empty)).isFalse();
  }

  @Test
  void allExpectedServiceFailuresCanBeRecordedAsWarnings() {
    var f = fields();
    f.put("status", 503);
    for (var code : RequestValues.EXPECTED_503) {
      f.put("error_code", code);
      assertThat(allowed("WARN", f)).as(code).isTrue();
    }
  }

  @Test
  void rejectsMismatchedFaults() {
    var f = fields();
    f.put("error_code", "odpt_unavailable");
    f.put("status", 503);
    f.put("fault", "internal");
    assertThat(allowed("ERROR", f)).isFalse();
    f.put("status", 500);
    assertThat(allowed("ERROR", f)).isFalse();
    f.put("site", "unknown");
    assertThat(allowed("INFO", f)).isFalse();
    assertThat(allowed("ERROR", f)).isTrue();
    f.put("frames", "x".repeat(498));
    assertThat(allowed("ERROR", f)).isFalse();
    f.put("frames", 123);
    assertThat(allowed("ERROR", f)).isFalse();
    f.put("fault", 123);
    assertThat(allowed("ERROR", f)).isFalse();
  }
}
