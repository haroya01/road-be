package com.haroya.road.riders;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.riders.fixture.BlindTickets;
import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.TestClock;
import java.security.KeyPair;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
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
  private static final String LINE = "8bc738b932", UP = "s003565", DOWN = "s003667";
  private static KeyPair KEY;
  @Autowired JdbcTemplate jdbc;
  @Autowired TestClock clock;
  @Autowired RiderDelays delays;
  private RestClient client;

  @BeforeAll
  static void key() throws Exception {
    KEY = BlindTickets.pair();
  }

  @BeforeEach
  void setup(@LocalServerPort int port) {
    clock.set(NOW);
    delays.clear();
    BlindTickets.insert(jdbc, "2026Q4", LocalDate.of(2026, 10, 1), KEY);
    client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (req, res) -> {})
            .build();
  }

  @AfterEach
  void cleanup() {
    delays.clear();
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

  private int tell(String ticket, String line, String toward, Integer minutes) {
    var body = new HashMap<String, Object>();
    body.put("line", line);
    body.put("toward", toward);
    body.put("minutes", minutes);
    var request = client.post().uri("/api/observed/delays");
    if (ticket != null) request.header(ObservedController.TICKET, ticket);
    return request.body(body).retrieve().toBodilessEntity().getStatusCode().value();
  }

  private String shown() {
    return delays.shown().getBody().delays().toString();
  }

  private static String late(String toward, int minutes) {
    return "Delay[line=" + LINE + ", toward=" + toward + ", minutes=" + minutes + "]";
  }

  @Test
  void oneReadingIsShownWithoutSayingHowManyOrWhen() throws Exception {
    assertThat(tell(ticket(), LINE, UP, 4)).isEqualTo(204);
    assertThat(shown()).isEqualTo("[" + late(UP, 4) + "]");
    assertThat(RiderDelays.Delay.class.getRecordComponents())
        .extracting("name")
        .containsExactly("line", "toward", "minutes");
  }

  @Test
  void theNewestReadingsDecideAndTheMiddleOneIsTold() throws Exception {
    for (int minutes : new int[] {4, 30, 5}) tell(ticket(), LINE, UP, minutes);
    tell(ticket(), LINE, DOWN, 8);
    assertThat(shown()).isEqualTo("[" + late(UP, 5) + ", " + late(DOWN, 8) + "]");
    clock.set(NOW.plus(Duration.ofMinutes(6)));
    tell(ticket(), LINE, UP, 0);
    assertThat(shown()).isEqualTo("[" + late(DOWN, 8) + "]");
  }

  @Test
  void readingsAreGoneAfterFifteenMinutes() throws Exception {
    tell(ticket(), LINE, UP, 4);
    clock.set(NOW.plus(Duration.ofMinutes(14)));
    assertThat(shown()).isNotEqualTo("[]");
    clock.set(NOW.plus(Duration.ofMinutes(15)));
    assertThat(shown()).isEqualTo("[]");
  }

  @Test
  void aTicketTellsOnce() throws Exception {
    String ticket = ticket();
    assertThat(tell(ticket, LINE, UP, 4)).isEqualTo(204);
    assertThat(tell(ticket, LINE, UP, 9)).isEqualTo(403);
    assertThat(tell(null, LINE, UP, 9)).isEqualTo(403);
    assertThat(shown()).isEqualTo("[" + late(UP, 4) + "]");
  }

  @Test
  void refusesWhatIsNotADelayAndKeepsTheTicket() throws Exception {
    String ticket = ticket();
    for (Integer minutes : new Integer[] {null, -1, 1, 2, 31})
      assertThat(tell(ticket, LINE, UP, minutes)).isEqualTo(400);
    assertThat(tell(ticket, LINE, "s000001", 4)).isEqualTo(400);
    assertThat(tell(ticket, null, UP, 4)).isEqualTo(400);
    assertThat(tell(ticket, LINE, UP, 4)).isEqualTo(204);
  }

  @Test
  void onlyTheAppReadsThem() {
    ResponseEntity<JsonNode> refused =
        client.get().uri("/api/lines/rider-delays").retrieve().toEntity(JsonNode.class);
    assertThat(refused.getStatusCode().value()).isEqualTo(401);
    assertThat(refused.getBody().toString()).isEqualTo("{\"error\":\"feed_pass\"}");
  }
}
