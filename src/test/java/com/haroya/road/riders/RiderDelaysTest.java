package com.haroya.road.riders;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.common.ApiException;
import com.haroya.road.odpt.api.TrainRuns;
import com.haroya.road.riders.fixture.BlindTickets;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.TestClock;
import java.security.KeyPair;
import java.security.Signature;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

@IntegrationTest
class RiderDelaysTest {
  private static final Instant NOW = Instant.parse("2026-12-25T07:50:00Z");
  private static final String LINE = "8bc738b932";
  private static final List<TrainRuns.Part> THROUGH = List.of(part(LINE, 1), part("other", 2));
  private static KeyPair KEY;
  @Autowired JdbcTemplate jdbc;
  @Autowired TestClock clock;
  @Autowired Clock time;
  @Autowired Tickets tickets;
  private RiderDelays delays;
  private Instant until;
  private RestClient client;

  @BeforeAll
  static void key() throws Exception {
    KEY = BlindTickets.pair();
  }

  @BeforeEach
  void setup(@LocalServerPort int port) {
    clock.set(NOW);
    until = Instant.MAX;
    delays = new RiderDelays(tickets, this::find, time);
    BlindTickets.insert(jdbc, "2026Q4", LocalDate.of(2026, 10, 1), KEY);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (req, res) -> {})
            .build();
  }

  @AfterEach
  void cleanup() {
    jdbc.update("delete from observed_spent where key_id>''");
    jdbc.update("delete from observed_keys where id>''");
  }

  private static String ticket() throws Exception {
    byte[] message = BlindTickets.random(32);
    var signature = Signature.getInstance("RSASSA-PSS");
    signature.setParameter(BlindRsa.PSS);
    signature.initSign(KEY.getPrivate());
    signature.update(message);
    return BlindTickets.header(message, signature.sign(), "2026Q4");
  }

  private static TrainRuns.Part part(String line, long train) {
    return new TrainRuns.Part(
        line, train, "Local", "s2", "credit", NOW, List.of(new TrainRuns.Leg("s1", "s2", 1, 2, 3)));
  }

  private Optional<TrainRuns.Run> find(String line, long train) {
    if (train == 1 || train == 2) return Optional.of(new TrainRuns.Run(THROUGH, until));
    return train == 3
        ? Optional.of(new TrainRuns.Run(List.of(part(line, 3)), Instant.MAX))
        : Optional.empty();
  }

  private static int status(Runnable call) {
    try {
      call.run();
      return 204;
    } catch (ApiException e) {
      return e.status().value();
    }
  }

  private int tell(String ticket, Long train, Integer minutes) {
    return status(() -> delays.tell(ticket, new RiderDelays.DelayRequest(LINE, train, minutes)));
  }

  private String shown() {
    return delays.shown().getBody().delays().stream()
        .map(d -> d.parts().stream().map(p -> p.train() + "").toList() + "+" + d.minutes())
        .toList()
        .toString();
  }

  @Test
  void oneReadingIsShownWithoutSayingHowManyOrWhen() throws Exception {
    assertThat(tell(ticket(), 1L, 4)).isEqualTo(204);
    assertThat(shown()).isEqualTo("[[1, 2]+4]");
    assertThat(RiderDelays.Delay.class.getRecordComponents())
        .extracting("name")
        .containsExactly("minutes", "parts");
  }

  @Test
  void ridersOnBothLinesOfAThroughTrainTellOfTheSameTrain() throws Exception {
    tell(ticket(), 1L, 4);
    tell(ticket(), 2L, 6);
    tell(ticket(), 2L, 6);
    assertThat(shown()).isEqualTo("[[1, 2]+6]");
  }

  @Test
  void theNewestReadingsDecideAndTheMiddleOneIsTold() throws Exception {
    for (int minutes : new int[] {4, 30, 5}) tell(ticket(), 1L, minutes);
    tell(ticket(), 3L, 8);
    assertThat(shown()).isEqualTo("[[1, 2]+5, [3]+8]");
    clock.set(NOW.plus(Duration.ofMinutes(6)));
    tell(ticket(), 1L, 0);
    assertThat(shown()).isEqualTo("[[3]+8]");
  }

  @Test
  void readingsAreGoneAfterFifteenMinutes() throws Exception {
    tell(ticket(), 1L, 4);
    clock.set(NOW.plus(Duration.ofMinutes(14)));
    assertThat(shown()).isNotEqualTo("[]");
    clock.set(NOW.plus(Duration.ofMinutes(15)));
    assertThat(shown()).isEqualTo("[]");
  }

  @Test
  void theTimesOfATrainAreNotShownAfterTheyMayNoLongerBeUsed() throws Exception {
    until = NOW.plusSeconds(60);
    tell(ticket(), 1L, 4);
    assertThat(shown()).isEqualTo("[[1, 2]+4]");
    clock.set(until);
    assertThat(shown()).isEqualTo("[]");
  }

  @Test
  void aTicketTellsOnce() throws Exception {
    String ticket = ticket();
    assertThat(tell(ticket, 1L, 4)).isEqualTo(204);
    assertThat(tell(ticket, 1L, 9)).isEqualTo(403);
    assertThat(tell(null, 1L, 9)).isEqualTo(403);
    assertThat(shown()).isEqualTo("[[1, 2]+4]");
  }

  @Test
  void refusesWhatIsNotADelayAndKeepsTheTicket() throws Exception {
    String ticket = ticket();
    for (Integer minutes : new Integer[] {null, -1, 1, 2, 31})
      assertThat(tell(ticket, 1L, minutes)).isEqualTo(400);
    assertThat(tell(ticket, 9L, 4)).isEqualTo(400);
    assertThat(tell(ticket, null, 4)).isEqualTo(400);
    assertThat(tell(ticket, 1L, 4)).isEqualTo(204);
  }

  @Test
  void onlyTheAppReadsThemAndATrainThatDoesNotRunIsRefused() throws Exception {
    ResponseEntity<JsonNode> refused =
        client.get().uri("/api/lines/rider-delays").retrieve().toEntity(JsonNode.class);
    assertThat(refused.getStatusCode().value()).isEqualTo(401);
    assertThat(refused.getBody().toString()).isEqualTo("{\"error\":\"feed_pass\"}");
    var unknown =
        client
            .post()
            .uri("/api/observed/delays")
            .header(ObservedController.TICKET, ticket())
            .body(Map.of("line", LINE, "train", 1, "minutes", 4))
            .retrieve()
            .toEntity(JsonNode.class);
    assertThat(unknown.getStatusCode().value()).isEqualTo(400);
  }
}
