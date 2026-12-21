package com.haroya.road.calendar;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.time.LocalDate;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ByteArrayResource;

class EventCatalogTest {
  private static final String EDIT =
      """
      [{"id":"snow","title":"雪の夜"}]
      """;
  private final EventCatalog catalog;

  EventCatalogTest() throws IOException {
    catalog = new EventCatalog(new ByteArrayResource(EDIT.getBytes(UTF_8)));
  }

  @Test
  void rejectsCorruptUtf8InTheDeploymentFile() {
    var bytes = EDIT.getBytes(UTF_8);
    bytes[EDIT.indexOf("雪")] = (byte) 0xff;
    assertThatThrownBy(() -> new EventCatalog(new ByteArrayResource(bytes)))
        .isInstanceOf(CharacterCodingException.class);
  }

  @Test
  void reportsThePositionOfTheDuplicate() {
    var duplicate =
        """
        [{"id":"snow","title":"A"},{"id":"snow","hidden":true}]
        """;
    assertThatThrownBy(() -> catalog.replace(duplicate))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("index 1");
  }

  @Test
  void acceptsEmptyAndRestoresTheSameVersionForTheSameBytes() {
    var original = catalog.current();
    catalog.replace("[]");
    assertThat(catalog.current().json()).isEqualTo("[]");
    assertThat(catalog.current().etag()).isNotEqualTo(original.etag());
    catalog.replace(EDIT);
    assertThat(catalog.current()).isEqualTo(original);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "null",
        "{}",
        "[] []",
        "[",
        "[null]",
        "[42]",
        "[{}]",
        "[{\"id\":\"a\",\"id\":\"b\",\"hidden\":true}]",
        "[{\"id\":\"a\",\"hidden\":true},{\"id\":\"a\",\"title\":\"B\"}]"
      })
  void rejectsInvalidDocumentsAndDuplicateIds(String json) {
    reject(json);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "\"id\":\"\",\"hidden\":true",
        "\"id\":\"a_B\",\"hidden\":true",
        "\"id\":1,\"hidden\":true",
        "\"id\":\"bad\"",
        "\"id\":\"b\",\"hidden\":true,\"title\":null",
        "\"id\":\"b\",\"hidden\":1,\"verified\":true",
        "\"id\":\"b\",\"scene\":\"snow\"",
        "\"id\":\"b\",\"verified\":1",
        "\"id\":\"b\",\"title\":7",
        "\"id\":\"b\",\"place\":\"　\"",
        "\"id\":\"b\",\"main\":false",
        "\"id\":\"b\",\"lineID\":\"\"",
        "\"id\":\"b\",\"kit\":\"unknown\"",
        "\"id\":\"b\",\"timeOfDay\":\"late\"",
        "\"id\":\"b\",\"sourceURL\":\"file:///test\"",
        "\"id\":\"b\",\"sourceName\":\"news\"",
        "\"id\":\"b\",\"placeURL\":\"https:/missing\"",
        "\"id\":\"b\",\"sourceURL\":\"http://a b\"",
        "\"id\":\"b\",\"start\":\"2027-01-01\"",
        "\"id\":\"b\",\"end\":\"2027-01-01\"",
        "\"id\":\"b\",\"start\":\"2027-02-29\",\"end\":\"2027-03-01\"",
        "\"id\":\"b\",\"start\":\"0000-01-01\",\"end\":\"0000-01-02\"",
        "\"id\":\"b\",\"start\":\"2027-02-02\",\"end\":\"2027-02-01\"",
        "\"id\":\"b\",\"start\":\"2028-01-01\",\"end\":\"2029-01-01\"",
        "\"id\":\"b\",\"additionalDates\":[\"2028-01-01\",\"2028-01-01\"]",
        "\"id\":\"b\",\"additionalDates\":\"2028-01-01\"",
        "\"id\":\"b\",\"start\":\"2028-02-29\",\"end\":\"2028-02-29\",\"additionalDates\":[\"2028-02-29\"]"
      })
  void badNeighborKeepsTheEntirePreviousVersion(String invalid) {
    reject(
        """
        [{"id":"first","hidden":true},{%s},{"id":"last","title":"Last"}]
        """
            .formatted(invalid));
  }

  @Test
  void checksIdGraphemePeriodAndExtraDayLimits() {
    String id = "a".repeat(64);
    String title = "が".repeat(60);
    var dates =
        IntStream.rangeClosed(1, 60)
            .mapToObj(i -> "\"" + LocalDate.of(2028, 12, 31).plusDays(i) + "\"")
            .collect(Collectors.joining(","));
    var valid =
        """
        [{"id":"%s","title":"%s","start":"2028-01-01","end":"2028-12-31","additionalDates":[%s]}]
        """
            .formatted(id, title, dates);
    catalog.replace(valid);
    assertThat(catalog.current().json()).isEqualTo(valid);
    reject(valid.replace(id, id + "b"));
    reject(valid.replace(title, title + "祭"));
    reject(valid.replace(dates, dates + ",\"2029-03-02\""));
  }

  @Test
  void readersNeverMixVersionsDuringReplacement() throws Exception {
    var controller = new EventsController(catalog);
    var edit = controller.events();
    catalog.replace("[]");
    var empty = controller.events();
    var start = new CyclicBarrier(2);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var writer =
          pool.submit(
              () -> {
                start.await(5, TimeUnit.SECONDS);
                for (int i = 0; i < 500; i++) catalog.replace(i % 2 == 0 ? EDIT : "[]");
                return null;
              });
      start.await(5, TimeUnit.SECONDS);
      for (int i = 0; i < 1000; i++) assertThat(controller.events()).isIn(edit, empty);
      writer.get(10, TimeUnit.SECONDS);
    }
  }

  private void reject(String json) {
    var previous = catalog.current();
    assertThatThrownBy(() -> catalog.replace(json)).isInstanceOf(IllegalArgumentException.class);
    assertThat(catalog.current()).isSameAs(previous);
  }
}
