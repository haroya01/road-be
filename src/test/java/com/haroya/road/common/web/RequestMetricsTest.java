package com.haroya.road.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTimeoutException;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

class RequestMetricsTest {
  @ParameterizedTest
  @CsvSource({
    "0,empty",
    "1,1B-1KiB",
    "1024,1B-1KiB",
    "1025,1-16KiB",
    "16384,1-16KiB",
    "16385,16-256KiB",
    "262144,16-256KiB",
    "262145,256KiB-1MiB",
    "1048576,256KiB-1MiB",
    "1048577,gt1MiB",
    "-1,unknown"
  })
  void size(long bytes, String expected) {
    assertThat(RequestMetrics.size(bytes)).isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource({"/api/me,false,500", "/api/odpt/trains,false,2000", "UNMATCHED,true,2000"})
  void httpDelay(String route, boolean multipart, long millis) {
    long boundary = millis * 1_000_000;
    assertThat(RequestMetrics.slow(route, multipart, boundary - 1)).isFalse();
    assertThat(RequestMetrics.slow(route, multipart, boundary)).isTrue();
  }

  @Test
  void aLargeFileWaitsForTheReader() {
    assertThat(RequestMetrics.slow("/api/timetables/{version}", false, 60_000_000_000L)).isFalse();
    assertThat(RequestMetrics.slow("/api/timetables", false, 500_000_000L)).isTrue();
  }

  @Test
  void executionAttemptsKeepTheFirstMaximumAndSumBeforeRounding() {
    var now = new AtomicLong();
    var sql = new RequestSql(now::get, true);
    var listener = new RequestSql.Listener();
    listener.jdbcExecuteStatementStart();
    listener.jdbcExecuteStatementEnd();
    try (var ignored = sql.bind()) {
      listener.jdbcPrepareStatementStart();
      listener.jdbcPrepareStatementEnd();
      listener.jdbcExecuteStatementStart();
      now.set(99_999_999);
      listener.jdbcExecuteStatementEnd();
      assertThat(sql.snapshot().slow()).isFalse();
      try (var nested = new RequestSql(now::get, true).bind()) {
        listener.jdbcExecuteStatementStart();
        listener.jdbcExecuteStatementEnd();
      }
      for (int i = 0; i < 2; i++) {
        listener.jdbcExecuteBatchStart();
        now.addAndGet(100_000_001);
        listener.jdbcExecuteBatchEnd();
      }
    }
    var result = sql.snapshot();
    assertThat(result.slow()).isTrue();
    assertThat(result.count()).isEqualTo(3);
    assertThat(result.totalMs()).isEqualTo(300);
    assertThat(result.maxMs()).isEqualTo(100);
    assertThat(result.maxAt()).isEqualTo(2);
    assertThat(result.batch()).isTrue();
  }

  @Test
  void missingListenerOrUnbalancedEventsNeverClaimZero() {
    assertThat(new RequestSql(() -> 0, false).snapshot()).isNull();
    var listener = new RequestSql.Listener();
    var sql = new RequestSql(() -> 0, true);
    try (var ignored = sql.bind()) {
      listener.jdbcExecuteStatementStart();
      assertThat(sql.snapshot()).isNull();
      listener.jdbcExecuteStatementEnd();
      listener.jdbcExecuteStatementEnd();
      assertThat(sql.snapshot()).isNull();
    }
  }

  @Test
  void boundedCausesAndFrames() {
    var cause = new SQLTimeoutException("private-note");
    var wrapped = new RuntimeException(cause);
    cause.initCause(wrapped);
    var fault = RequestFault.from(wrapped);
    assertThat(fault.kind()).isEqualTo("db_timeout");
    assertThat(fault.site()).startsWith("common.web.RequestMetricsTest#boundedCausesAndFrames:");
    var limiter = new RequestFault.Window();
    assertThat(limiter.claim(fault, Instant.EPOCH)).isTrue();
    assertThat(limiter.claim(fault, Instant.EPOCH.plusSeconds(59))).isFalse();
    assertThat(limiter.claim(fault, Instant.EPOCH.plusSeconds(60))).isTrue();
    var hidden = new RuntimeException();
    hidden.setStackTrace(
        new StackTraceElement[] {
          new StackTraceElement(getClass().getName(), "privateInput", "hidden", 5)
        });
    assertThat(RequestFault.from(hidden).site()).isEqualTo("unknown");
  }

  @Test
  void identifiesDatabaseAndDecodeFailuresWithinFourCauses() {
    for (var constraint :
        List.of(
            new DataIntegrityViolationException("hidden"),
            new SQLIntegrityConstraintViolationException(),
            new org.hibernate.exception.ConstraintViolationException(
                "hidden", new SQLException(), "constraint"))) {
      assertThat(RequestFault.from(constraint).kind()).isEqualTo("db_constraint");
    }
    for (var connection :
        List.of(
            new SQLNonTransientConnectionException(),
            new org.hibernate.exception.JDBCConnectionException("hidden", new SQLException()))) {
      assertThat(RequestFault.from(connection).kind()).isEqualTo("db_connection");
    }
    var decode =
        org.junit.jupiter.api.Assertions.assertThrows(
            JacksonException.class, () -> JsonMapper.builder().build().readTree("{"));
    assertThat(RequestFault.from(decode).kind()).isEqualTo("decode");
    Throwable timeout = new QueryTimeoutException("hidden");
    for (int i = 0; i < 3; i++) timeout = new IllegalStateException(timeout);
    assertThat(RequestFault.from(timeout).kind()).isEqualTo("db_timeout");
    assertThat(RequestFault.from(new IllegalStateException(timeout)).kind()).isEqualTo("internal");
  }

  @Test
  void limitsValidatedFramesAndRetainsOnlyRecentSites() {
    String type = getClass().getName();
    String method = "boundedCausesAndFrames";
    var failure = new IllegalStateException("hidden");
    failure.setStackTrace(
        new StackTraceElement[] {
          new StackTraceElement(type, method, "hidden", 0),
          new StackTraceElement(type, method, "hidden", 1000000),
          new StackTraceElement(type, "bad input", "hidden", 1),
          new StackTraceElement(type + "Missing", method, "hidden", 1),
          new StackTraceElement(type, method, "hidden", 11),
          new StackTraceElement(type, method, "hidden", 11),
          new StackTraceElement(type, method, "hidden", 12),
          new StackTraceElement(type, method, "hidden", 13),
          new StackTraceElement(type, method, "hidden", 14)
        });
    var fault = RequestFault.from(failure);
    String prefix = "common.web.RequestMetricsTest#boundedCausesAndFrames:";
    assertThat(fault.site()).isEqualTo(prefix + "11");
    assertThat(fault.frames()).containsExactly(prefix + "12", prefix + "13");
    var window = new RequestFault.Window();
    assertThat(window.claim(fault, Instant.EPOCH)).isTrue();
    for (int i = 100; i < 228; i++)
      assertThat(window.claim(new RequestFault("internal", prefix + i, List.of()), Instant.EPOCH))
          .isTrue();
    assertThat(window.claim(fault, Instant.EPOCH)).isTrue();
  }
}
