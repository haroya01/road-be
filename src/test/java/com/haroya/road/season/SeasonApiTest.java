package com.haroya.road.season;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class SeasonApiTest {
  @Autowired TestClock clock;
  @Autowired QueryContracts contracts;
  @Autowired JsonMapper json;
  private RestClient client;

  @BeforeEach
  void setup(@LocalServerPort int port) {
    client = RestClient.builder().baseUrl("http://localhost:" + port + "/api/seasons").build();
  }

  @Test
  void changesAtTokyoMidnightAndKeepsTheSameQuestsInHistory() throws Exception {
    clock.set(Instant.parse("2026-12-31T14:59:59.999999Z"));
    var december = get("current");
    assertThat(december)
        .isEqualTo(
            json.readTree(
                """
      {"month":"2026-12","categories":["stations","dayDistance"],"quests":[
      {"id":"2026-12-odakyu","title":"小田急線に乗る","note":"小田原線","kind":"rideLine","target":"小田急電鉄/小田原線","count":null},
      {"id":"2026-12-distance","title":"100km乗る","note":null,"kind":"distance","target":null,"count":100},
      {"id":"2026-12-kanagawa","title":"神奈川県で降りる","note":null,"kind":"visitPrefecture","target":"神奈川県","count":null}
      ]}
      """));
    clock.set(Instant.parse("2026-12-31T15:00:00Z"));
    var current = get("current");
    assertThat(current.get("month").asString()).isEqualTo("2027-01");
    assertThat(current.get("quests").size()).isEqualTo(3);
    assertThat(current.at("/quests/1/id").asString()).isEqualTo("2027-01-distance");
    var past = get("past");
    assertThat(past.isArray()).isTrue();
    assertThat(past.size()).isEqualTo(2);
    assertThat(past.at("/0/month")).isEqualTo(december.get("month"));
    assertThat(past.at("/0/categories")).isEqualTo(december.get("categories"));
    assertThat(past.at("/0/quests")).isEqualTo(december.get("quests"));
    assertThat(past.at("/0/finalized").booleanValue()).isFalse();
    assertThat(past.at("/1/month").asString()).isEqualTo("2026-11");
    assertThat(past.at("/1/finalized").booleanValue()).isTrue();
    assertThat(past.at("/1/quests/1/kind").asString()).isEqualTo("visitStations");
    assertThat(past.at("/1/quests/1/count").intValue()).isEqualTo(10);
  }

  @Test
  void previousMonthClosesAtTheStartOfDayFourInTokyo() throws Exception {
    clock.set(Instant.parse("2027-02-03T14:59:59.999999Z"));
    assertThat(get("past").at("/0/finalized").booleanValue()).isFalse();
    clock.set(Instant.parse("2027-02-03T15:00:00Z"));
    assertThat(get("past").at("/0/finalized").booleanValue()).isTrue();
    assertThat(get("current").at("/quests/1/kind").asString()).isEqualTo("visitStations");
  }

  @Test
  void historyExcludesCurrentAndFutureEvenWhenEmpty() throws Exception {
    clock.set(Instant.parse("2026-11-01T00:00:00Z"));
    assertThat(get("past")).isEqualTo(json.createArrayNode());
  }

  @Test
  void loadsAllEarlierMonthsWithThreeQuestsInOnePairOfQueries() throws Exception {
    clock.set(Instant.parse("2027-12-01T00:00:00Z"));
    var past = get("past");
    assertThat(past.size()).isEqualTo(13);
    for (var month : past) {
      assertThat(month.get("quests").size()).isEqualTo(3);
      for (var quest : month.get("quests")) {
        assertThat(quest.get("id").asString()).startsWith(month.get("month").asString() + "-");
      }
    }
  }

  @Test
  void undeployedMonthDoesNotPublishGuessedQuestsOrHideHistory() throws Exception {
    clock.set(Instant.parse("2028-02-01T00:00:00Z"));
    var missing =
        contracts
            .capture(
                "season-current",
                () ->
                    client
                        .get()
                        .uri("/current")
                        .retrieve()
                        .onStatus(HttpStatusCode::isError, (request, response) -> {})
                        .toEntity(JsonNode.class))
            .value();
    assertThat(missing.getStatusCode().value()).isEqualTo(503);
    assertThat(missing.getBody().get("error").asString()).isEqualTo("season_unavailable");
    var past = get("past");
    assertThat(past.size()).isEqualTo(14);
    assertThat(past.at("/0/month").asString()).isEqualTo("2027-12");
    assertThat(past.at("/0/finalized").booleanValue()).isTrue();
  }

  private JsonNode get(String path) throws Exception {
    return contracts
        .capture(
            "season-" + path, () -> client.get().uri("/" + path).retrieve().body(JsonNode.class))
        .value();
  }
}
