package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.client.RestClient;

@IntegrationTest
@TestPropertySource(
    properties = {"ODPT_TOKEN=", "ODPT_CHALLENGE_TOKEN=", "ODPT_CHALLENGE_TOKEN_FILE="})
class OdptApiTest {
  @LocalServerPort int port;

  @ParameterizedTest
  @ValueSource(strings = {"notices", "trains", "fares"})
  void missingCredentialsNeverRequireDeviceOrDatabase(
      String feed, @Autowired QueryContracts contracts) throws Exception {
    String query = feed.equals("fares") ? "?from=s003565&to=s003667" : "";
    var result = contracts.capture("odpt-relay-" + feed, () -> get(feed + query));
    assertThat(result.queries()).isEmpty();
    assertThat(result.value()).isEqualTo("503 {\"error\":\"odpt_unavailable\"}");
  }

  @Test
  void fareNeedsBothStations() {
    assertThat(get("fares?from=s003565")).isEqualTo("400 {\"error\":\"missing_parameter\"}");
  }

  private String get(String path) {
    return RestClient.create("http://localhost:" + port)
        .get()
        .uri("/api/odpt/" + path)
        .exchange(
            (request, response) ->
                response.getStatusCode().value() + " " + response.bodyTo(String.class));
  }
}
