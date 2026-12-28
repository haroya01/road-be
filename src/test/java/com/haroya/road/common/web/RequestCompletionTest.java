package com.haroya.road.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.haroya.road.common.logging.LogOutput;
import jakarta.servlet.DispatcherType;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestCompletionTest {
  private final RequestFilter filter =
      new RequestFilter(() -> 0L, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
  private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/private-note");

  @Test
  void redispatchReusesIdAndOnlyOneCompletionWins() throws Exception {
    assertThat(filter.complete(request, 400, 0, 0, false)).isNull();
    var response = new MockHttpServletResponse();
    filter.measurementEnabled(true);
    filter.doFilter(request, response, (req, res) -> {});
    var id = response.getHeader("X-Request-Id");
    for (var dispatch : new DispatcherType[] {DispatcherType.ERROR, DispatcherType.ASYNC}) {
      response.reset();
      request.setDispatcherType(dispatch);
      filter.doFilter(request, response, (req, res) -> {});
      assertThat(response.getHeader("X-Request-Id")).isEqualTo(id);
    }
    var events =
        IntStream.range(0, 32)
            .parallel()
            .mapToObj(i -> filter.complete(request, 400, 500_000_000, 1024, false))
            .filter(Objects::nonNull)
            .toList();
    assertThat(events).hasSize(1);
    var event = events.getFirst();
    assertThat(event.level()).isEqualTo("WARN");
    assertThat(event.error()).isEqualTo("http_4xx");
    assertThat(event.size()).isEqualTo("1B-1KiB");
    assertThat(event.durationMs()).isEqualTo(500);
  }

  @Test
  void unknownMethodAndMissingListener() throws Exception {
    request.setMethod("private-note");
    filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {});
    var event = filter.complete(request, 502, -1, 0, false);
    assertThat(event.method()).isEqualTo("OTHER");
    assertThat(event.sql()).isNull();
    assertThat(event.durationMs()).isNull();
    assertThat(event.fault()).isEqualTo("internal");
    assertThat(event.site()).isEqualTo("unknown");
    assertThat(event.error()).isEqualTo("http_5xx");
    assertThat(event.level()).isEqualTo("ERROR");
  }

  @Test
  void cancellationIsNotACompletedBody() throws Exception {
    filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {});
    var event = filter.complete(request, 200, 700_000_000, 234, true);
    assertThat(event.size()).isEqualTo("unknown");
    assertThat(event.aborted()).isTrue();
    assertThat(event.level()).isEqualTo("INFO");
  }

  @Test
  void isolatesFrameworkEventsAndRestoresOuterContext() throws Exception {
    var context = new LoggerContext();
    context.setMDCAdapter(MDC.getMDCAdapter());
    context.start();
    var events = new ListAppender<ILoggingEvent>();
    events.addFilter(new com.haroya.road.common.logging.OutputFilter());
    events.start();
    context.getLogger("road.events").addAppender(events);
    var output = new LogOutput();
    output.setContext(context);
    output.start();
    context.getLogger("org.springframework").addAppender(output);
    var outer = Map.of("private-note", "hidden");
    MDC.setContextMap(outer);
    try {
      var response = new MockHttpServletResponse();
      filter.doFilter(
          request,
          response,
          (req, res) -> {
            var expected = Map.of("request_id", response.getHeader("X-Request-Id"));
            assertThat(MDC.getCopyOfContextMap()).isEqualTo(expected);
            context.getLogger("org.springframework").warn("hidden");
            output.ready();
            assertThat(MDC.getCopyOfContextMap()).isEqualTo(expected);
          });
      assertThat(MDC.getCopyOfContextMap()).isEqualTo(outer);
      assertThat(events.list)
          .hasSize(2)
          .allSatisfy(
              event -> {
                assertThat(event.getMDCPropertyMap()).isEmpty();
                assertThat(event.getKeyValuePairs())
                    .noneMatch(pair -> pair.key.equals("request_id"));
              });
    } finally {
      MDC.clear();
      context.stop();
    }
  }

  @Test
  void failedDispatchRestoresAnEmptyContextAndLimitsRepeatedFrames() throws Exception {
    MDC.clear();
    for (int i = 0; i < 2; i++) {
      var req = new MockHttpServletRequest("GET", "/private-note");
      assertThatThrownBy(
              () -> filter.doFilter(req, new MockHttpServletResponse(), (r, s) -> fail()))
          .isInstanceOf(IllegalStateException.class);
      assertThat(MDC.getCopyOfContextMap()).isNull();
      var event = filter.complete(req, 500, 0, 10, false);
      assertThat(event.frames()).hasSize(i == 0 ? 2 : 0);
    }
  }

  private void fail() {
    throw new IllegalStateException("private-note");
  }

  @Test
  void missingDispatchAndAlreadyCommittedResponseDoNotIssueAnotherId() throws Exception {
    var response = new MockHttpServletResponse();
    request.setDispatcherType(DispatcherType.ERROR);
    filter.doFilter(request, response, (req, res) -> {});
    assertThat(response.getHeader("X-Request-Id")).isNull();
    request.setDispatcherType(DispatcherType.REQUEST);
    request.setMethod("HEAD");
    response.flushBuffer();
    filter.doFilter(request, response, (req, res) -> {});
    assertThat(response.getHeader("X-Request-Id")).isNull();
    assertThat(filter.complete(request, 200, 0, 4096, false).size()).isEqualTo("empty");
  }

  @Test
  void emitsSlowBatchAndUnknownMeasurementThroughTheSameFilter() throws Exception {
    var context = new LoggerContext();
    context.setMDCAdapter(MDC.getMDCAdapter());
    context.start();
    try {
      var events = new ListAppender<ILoggingEvent>();
      events.addFilter(new com.haroya.road.common.logging.OutputFilter());
      events.start();
      context.getLogger("road.events").addAppender(events);
      var output = new LogOutput();
      output.setContext(context);
      var emit = output.requests();
      var now = new AtomicLong();
      var timed = new RequestFilter(now::get, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
      timed.measurementEnabled(true);
      timed.doFilter(
          request,
          new MockHttpServletResponse(),
          (req, res) -> {
            var listener = new RequestSql.Listener();
            listener.jdbcExecuteBatchStart();
            now.set(100_000_000);
            listener.jdbcExecuteBatchEnd();
          });
      emit.accept(timed.complete(request, 200, 500_000_000, 20, false));
      var retry = new MockHttpServletRequest("GET", "/private-note");
      filter.doFilter(retry, new MockHttpServletResponse(), (req, res) -> {});
      emit.accept(filter.complete(retry, 200, -1, 10, true));
      assertThat(events.list).hasSize(2);
      assertThat(events.list.getFirst().getKeyValuePairs())
          .extracting(pair -> pair.key)
          .contains("slow_http", "slow_sql", "sql_batch", "sql_max_at")
          .doesNotContain("sql_unknown");
      assertThat(events.list.getLast().getKeyValuePairs())
          .extracting(pair -> pair.key)
          .contains("aborted", "sql_unknown")
          .doesNotContain("duration_ms", "sql_count");
    } finally {
      context.stop();
    }
  }

  @ParameterizedTest
  @CsvSource({"time,400", "dwell,400", "access,400", "card_limit,429", "card_not_sent,502"})
  void reachAndRideQuestionErrorsKeepTheirExistingLogGroup(String code, int status)
      throws Exception {
    filter.doFilter(
        request, new MockHttpServletResponse(), (r, s) -> RequestLog.error(request, code));
    var event = filter.complete(request, status, 0, 1, false);
    assertThat(event.error()).isEqualTo("other");
    assertThat(event.level()).isEqualTo(status >= 500 ? "ERROR" : "INFO");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "challenge_limit",
        "station",
        "stations",
        "since",
        "category",
        "push_token",
        "push_limit"
      })
  void keepsOnlyExactErrorCodes(String registered) throws Exception {
    for (var code : List.of(registered, registered + " private-note")) {
      var req = new MockHttpServletRequest("GET", "/private-note");
      filter.doFilter(req, new MockHttpServletResponse(), (r, s) -> RequestLog.error(req, code));
      assertThat(filter.complete(req, 400, 0, 1, false).error())
          .isEqualTo(code.equals(registered) ? registered : "other");
    }
  }
}
