package com.haroya.road.calendar;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestClock;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class EventsApiTest {
  @Test
  void revalidatesTheSameVersionAcrossTokyoMidnight(
      @LocalServerPort int port, @Autowired QueryContracts contracts, @Autowired TestClock clock)
      throws Exception {
    var events = RestClient.create("http://localhost:" + port + "/api/events");
    var midnight = Instant.parse("2026-12-31T15:00:00Z");
    clock.set(midnight.minusMillis(1));
    var first =
        contracts
            .capture("calendar-events-list", () -> events.get().retrieve().toEntity(byte[].class))
            .value();
    assertThat(first.getStatusCode().value()).isEqualTo(200);
    assertThat(first.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_JSON))
        .isTrue();
    assertThat(JsonMapper.builder().build().readTree(first.getBody()).isArray()).isTrue();
    String tag = first.getHeaders().getETag();
    assertThat(tag).matches("\"[0-9a-f]{64}\"");

    clock.set(midnight);
    var cached =
        contracts
            .capture(
                "calendar-events-unchanged",
                () -> events.get().ifNoneMatch(tag).retrieve().toEntity(byte[].class))
            .value();
    assertThat(cached.getStatusCode().value()).isEqualTo(304);
    assertThat(cached.getHeaders().getETag()).isEqualTo(tag);
    assertThat(cached.getBody()).isNull();

    var stale = events.get().ifNoneMatch("\"old\"").retrieve().toEntity(byte[].class);
    assertThat(stale.getStatusCode().value()).isEqualTo(200);
    assertThat(stale.getHeaders().getETag()).isEqualTo(tag);
    assertThat(stale.getBody()).isEqualTo(first.getBody());
  }

  @Test
  void publishesEditsHidesAndNewEventsAsOneArray(
      @LocalServerPort int port, @Autowired EventCatalog catalog) throws Exception {
    var client = RestClient.create("http://localhost:" + port + "/api/events");
    var original = catalog.current();
    String changes =
        """
        [
          {"id":"snow","title":"雪の夜","verified":false},
          {"id":"lights","hidden":true},
          {"id":"fair-27","title":"朝市","main":"s000590","lineID":"6d7b38941e",
           "timeOfDay":"day","kit":"market","start":"2027-12-31","end":"2028-01-01",
           "additionalDates":["2028-01-03"],"intro":"冬の市","place":"駅前",
           "placeURL":"http://example.org/map","accessLine":"徒歩","weather":"晴",
           "sourceName":"主催者","sourceURL":"https://example.org/fair"}
        ]
        """;
    try {
      catalog.replace(
          """
          [{"id":"snow","title":"旧題"},{"id":"lights","title":"夜景"}]
          """);
      var oldTag = client.get().retrieve().toEntity(byte[].class).getHeaders().getETag();
      catalog.replace(changes);
      var response = client.get().ifNoneMatch(oldTag).retrieve().toEntity(byte[].class);
      assertThat(response.getStatusCode().value()).isEqualTo(200);
      assertThat(response.getBody()).isEqualTo(changes.getBytes(UTF_8));
      var hash = MessageDigest.getInstance("SHA-256").digest(response.getBody());
      assertThat(response.getHeaders().getETag())
          .isEqualTo("\"" + HexFormat.of().formatHex(hash) + "\"");
    } finally {
      catalog.replace(original.json());
    }
  }
}
