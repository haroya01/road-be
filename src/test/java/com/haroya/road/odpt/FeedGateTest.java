package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import java.util.Arrays;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.server.PathContainer;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.client.RestClient;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.pattern.PathPatternParser;

@IntegrationTest
@TestPropertySource(
    properties = {
      "road.feed.pass-required=true",
      "ODPT_TOKEN=",
      "ODPT_CHALLENGE_TOKEN=",
      "ODPT_CHALLENGE_TOKEN_FILE="
    })
class FeedGateTest {
  @LocalServerPort int port;
  @Autowired FeedPasses passes;

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/api/odpt/trains",
        "/api/odpt/notices",
        "/api/odpt/fares?from=s003565&to=s003667",
        "/api/stations/s003908/info",
        "/api/lines/status",
        "/api/lines/8bc738b932/delays",
        "/api/lines/655f3e84e3/running",
        "/api/stations/s003908/timetable/655f3e84e3",
        "/api/reach?origin=s003908&home=s003908"
      })
  void publicDataIsReadOnlyWithAPass(String path) {
    assertThat(get(path, null)).isEqualTo("401 {\"error\":\"feed_pass\"}");
    assertThat(get(path, "pass")).isEqualTo("401 {\"error\":\"feed_pass\"}");
    assertThat(get(path, passes.issue().pass())).doesNotStartWith("401");
  }

  @Test
  void everyReadOfPublicDataIsBehindTheGate(
      @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mapping) {
    var open =
        mapping.getHandlerMethods().entrySet().stream()
            .filter(e -> e.getValue().getBeanType().getPackage() == FeedGate.class.getPackage())
            .flatMap(e -> e.getKey().getPatternValues().stream())
            .filter(
                path ->
                    Stream.concat(Arrays.stream(FeedGate.PATHS), Arrays.stream(FeedGate.REQUIRED))
                        .map(PathPatternParser.defaultInstance::parse)
                        .noneMatch(p -> p.matches(PathContainer.parsePath(path))))
            .toList();
    assertThat(open).containsExactly("/api/odpt/pass");
  }

  private String get(String path, String pass) {
    var request = RestClient.create("http://localhost:" + port).get().uri(path);
    if (pass != null) request.header(FeedGate.PASS, pass);
    return request.exchange(
        (sent, response) -> response.getStatusCode().value() + " " + response.bodyTo(String.class));
  }
}
