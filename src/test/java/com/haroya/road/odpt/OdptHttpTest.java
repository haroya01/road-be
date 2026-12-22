package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class OdptHttpTest {
  @TempDir static Path dir;
  private static FakeOdpt server;
  @TestBean OdptClient odptClient;

  static OdptClient odptClient() throws IOException {
    server = new FakeOdpt();
    return new OdptClient(
        JsonMapper.builder().build(), server.base(), server.base(), Duration.ofSeconds(3));
  }

  @DynamicPropertySource
  static void settings(DynamicPropertyRegistry properties) {
    properties.add("ODPT_TOKEN", OdptRelayTest::randomKey);
    properties.add("ODPT_CHALLENGE_TOKEN", () -> "");
    properties.add("ODPT_CHALLENGE_TOKEN_FILE", () -> dir.resolve("challenge").toString());
    properties.add("odpt.operators", () -> "Toei,Keio");
  }

  @AfterAll
  static void stop() {
    if (server != null) server.close();
  }

  @Test
  void appRequestsShareStationIndex(
      @LocalServerPort int port,
      @Autowired QueryContracts contracts,
      @Autowired TestClock time,
      @Autowired OdptRelay relay)
      throws Exception {
    var app = RestClient.create("http://localhost:" + port + "/api/odpt");
    time.set(OdptRelayTest.NOW);
    server.body = OdptRelayTest.TRAIN;
    contracts.capture("odpt-lines-refresh", relay::trains);
    var trains = app.get().uri("/trains").retrieve().toEntity(JsonNode.class);
    assertThat(trains.getHeaders().getCacheControl()).isEqualTo("no-store");
    assertThat(trains.getBody().path("asOf").asString()).isEqualTo(OdptRelayTest.NOW.toString());
    assertThat(trains.getBody().at("/items/0/line").asString()).isEqualTo("8bc738b932");
    server.body =
        """
      [{"odpt:railway":"odpt.Railway:Toei.Shinjuku","odpt:trainInformationText":{"ja":"試験"}}]
      """;
    contracts.capture("odpt-feed-refresh", relay::notices);
    var notices = app.get().uri("/notices").retrieve().body(JsonNode.class);
    assertThat(notices.at("/items/0/text").asString()).isEqualTo("試験");
    var lines = RestClient.create("http://localhost:" + port + "/api/lines");
    var status =
        contracts
            .capture(
                "odpt-lines-status",
                () -> lines.get().uri("/status").retrieve().toEntity(JsonNode.class))
            .value()
            .getBody();
    assertThat(status.path("items").values())
        .anySatisfy(
            item -> {
              assertThat(item.path("line").asString()).isEqualTo("8bc738b932");
              assertThat(item.at("/official/0/text").asString()).isEqualTo("試験");
              assertThat(item.at("/estimates/0/estimated").asBoolean()).isTrue();
              assertThat(item.at("/estimates/0/reason").asString()).isEqualTo("tooFewTrains");
              assertThat(item.at("/estimates/0/medianSeconds").isNull()).isTrue();
            });
    assertThat(server.count("TrainInformation")).isOne();
    server.body =
        """
      [{"odpt:fromStation":"odpt.Station:Toei.Shinjuku.A","odpt:toStation":"odpt.Station:Toei.Shinjuku.B",
        "odpt:ticketFare":200,"odpt:icCardFare":198}]
      """;
    var fares =
        contracts
            .capture(
                "odpt-feed-refresh",
                () ->
                    app.get().uri("/fares?from=s003565&to=s003667").retrieve().body(JsonNode.class))
            .value();
    assertThat(fares.at("/items/0/ic").asInt()).isEqualTo(198);
    assertThat(server.count("Railway")).isOne();
    server.body = OdptRelayTest.TRAIN;
    server.affected = uri -> uri.contains("odpt.Operator:Keio");
    server.status = 403;
    var file = dir.resolve("challenge");
    Files.writeString(file, OdptRelayTest.randomKey());
    time.set(time.instant().plusSeconds(6));
    var partial = app.get().uri("/trains").retrieve().toEntity(JsonNode.class);
    assertThat(partial.getStatusCode().value()).isEqualTo(200);
    assertThat(partial.getBody().path("complete").asBoolean()).isTrue();
    assertThat(partial.getBody().path("items").size()).isOne();
    assertThat(partial.getBody().at("/items/0/operator").asString()).isEqualTo("Toei");
    assertThat(partial.getBody().path("source").asString()).doesNotContain("京王電鉄");
    server.status = 200;
    assertThat(app.get().uri("/trains").retrieve().body(JsonNode.class).path("items").size())
        .isOne();
    assertThat(server.callsFor("Keio")).isOne();
    Files.writeString(file, OdptRelayTest.randomKey());
    time.set(time.instant().plusSeconds(6));
    var restored = app.get().uri("/trains").retrieve().body(JsonNode.class);
    assertThat(restored.at("/items/1/operator").asString()).isEqualTo("Keio");
    assertThat(restored.path("source").asString()).contains("京王電鉄");
    assertThat(server.count("Train")).isEqualTo(2);
  }
}
