package com.haroya.road.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;

import com.haroya.road.common.ApiException;
import com.haroya.road.support.IntegrationTest;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@IntegrationTest
class UploadLimitTest {
  @Autowired UploadLimit limit;

  @Test
  void uploadUsesSocketInactivityTimeout(@Autowired ServletWebServerApplicationContext context) {
    var connector = ((TomcatWebServer) context.getWebServer()).getTomcat().getConnector();
    var protocol = (AbstractHttp11Protocol<?>) connector.getProtocolHandler();
    assertThat(protocol.getDisableUploadTimeout()).isTrue();
    assertThat(protocol.getConnectionTimeout()).isEqualTo(60000);
  }

  @Test
  void capsRequestsBeforeReadingAndFreesCapacityOnDisconnect() throws Exception {
    for (int i = 0; i < 2; i++)
      assertThatThrownBy(() -> receive(8)).isInstanceOf(IOException.class);
  }

  private void receive(int remaining) throws IOException, jakarta.servlet.ServletException {
    if (remaining == 0) {
      for (var path :
          List.of("/api/cards/schedules", "/api/sightings", "/api/flags", "/api/flags/notebook")) {
        var request = new MockHttpServletRequest("POST", path);
        request.setContent(new byte[] {1});
        var response = new MockHttpServletResponse();
        limit.doFilter(request, response, (req, res) -> fail());
        assertThat(request.getInputStream().read()).isOne();
        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getHeader("Retry-After")).isEqualTo("2");
        assertThat(response.getContentAsString()).isEqualTo("{\"error\":\"upload_busy\"}");
      }
      var change = new MockHttpServletResponse();
      limit.doFilter(
          new MockHttpServletRequest("PUT", "/api/flags/1/photo"), change, (req, res) -> fail());
      assertThat(change.getStatus()).isEqualTo(503);
      var sync = new MockHttpServletRequest("POST", "/api/flags/sync");
      limit.doFilter(
          sync, new MockHttpServletResponse(), (req, res) -> req.setAttribute("passed", true));
      assertThat(sync.getAttribute("passed")).isEqualTo(true);
      throw new IOException();
    }
    limit.doFilter(
        new MockHttpServletRequest("POST", "/api/cards/schedules"),
        new MockHttpServletResponse(),
        (req, res) -> receive(remaining - 1));
  }

  @Test
  void onlyTwoProcessAndOnlyFourCanWait() throws Exception {
    var group = new CountDownLatch(2);
    var overflow = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var active = new AtomicInteger();
    var completed = new AtomicInteger();
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var jobs = new ArrayList<java.util.concurrent.Future<?>>();
      try {
        for (int i = 0; i < 7; i++)
          jobs.add(
              pool.submit(
                  () -> {
                    var response = new MockHttpServletResponse();
                    try (var slot = limit.acquire(response)) {
                      assertThat(active.incrementAndGet()).isLessThanOrEqualTo(2);
                      group.countDown();
                      assertThat(release.await(8, TimeUnit.SECONDS)).isTrue();
                      active.decrementAndGet();
                      completed.incrementAndGet();
                    } catch (ApiException e) {
                      assertThat(e.status().value()).isEqualTo(503);
                      assertThat(e.getMessage()).isEqualTo("upload_busy");
                      assertThat(response.getHeader("Retry-After")).isEqualTo("2");
                      overflow.countDown();
                    }
                    return null;
                  }));
        assertThat(group.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(overflow.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(completed).hasValue(0);
      } finally {
        release.countDown();
      }
      for (var job : jobs) job.get(5, TimeUnit.SECONDS);
      assertThat(completed).hasValue(6);
    }
  }

  @Test
  void conversionFailuresReturnBothSlots() {
    for (int i = 0; i < 3; i++)
      assertThatThrownBy(
              () -> {
                try (var first = limit.acquire(new MockHttpServletResponse());
                    var second = limit.acquire(new MockHttpServletResponse())) {
                  throw new IOException();
                }
              })
          .isInstanceOf(IOException.class);
  }
}
