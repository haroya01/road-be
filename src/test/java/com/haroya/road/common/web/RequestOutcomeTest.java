package com.haroya.road.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import ch.qos.logback.core.spi.FilterReply;
import com.haroya.road.common.logging.LogOutput;
import com.haroya.road.common.logging.OutputFilter;
import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;

class RequestOutcomeTest {
  private final ListAppender<ILoggingEvent> events = new ListAppender<>();
  private final LogOutput output = new LogOutput();

  RequestOutcomeTest() {
    var context = new LoggerContext();
    context.setMDCAdapter(MDC.getMDCAdapter());
    output.setContext(context);
    events.setContext(context);
    events.start();
    context.getLogger("road.events").addAppender(events);
  }

  private RequestLog.Summary finish(
      int status, String code, Throwable error, boolean aborted, long nanos) {
    var request = new MockHttpServletRequest("GET", "/");
    var log = new RequestLog(request, () -> 0, true);
    request.setAttribute(RequestLog.class.getName(), log);
    if (code != null) RequestLog.error(request, code);
    if (error != null) log.failed(error);
    return log.finish(status, nanos, 100, aborted, new RequestFault.Window(), Clock.systemUTC());
  }

  @Test
  void everyOutcomeReachesTheLog() {
    var dropped = new ArrayList<String>();
    for (int status : new int[] {200, 204, 302, 304, 400, 403, 404, 413, 429, 500, 502, 503})
      for (String code :
          Arrays.asList(
              null, "not_found", "forbidden", "internal_error", "odpt_unavailable", "unlisted"))
        for (Throwable error : Arrays.asList(null, new IOException(), new IllegalStateException()))
          for (boolean aborted : new boolean[] {false, true})
            for (long nanos : new long[] {-1, 1, 60_000_000_000L}) {
              events.list.clear();
              output.requests().accept(finish(status, code, error, aborted, nanos));
              if (new OutputFilter().decide(events.list.getFirst()) != FilterReply.ACCEPT)
                dropped.add(status + " " + code + " " + error + " " + aborted + " " + nanos);
            }
    assertThat(dropped).isEmpty();
  }

  @Test
  void clientLeavingAfterTheResponseStartedIsNotAnError() {
    var summary = finish(200, "internal_error", new IOException(), true, 1);
    assertThat(summary.error()).isNull();
    assertThat(summary.fault()).isNull();
    assertThat(summary.aborted()).isTrue();
  }

  @Test
  void failureAfterTheResponseStartedKeepsItsFault() {
    var summary = finish(200, "internal_error", new IllegalStateException(), false, 1);
    assertThat(summary.error()).isNull();
    assertThat(summary.fault()).isEqualTo("internal");
    assertThat(summary.level()).isEqualTo("ERROR");
  }
}
