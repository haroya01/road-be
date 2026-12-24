package com.haroya.road.catalog;

import static com.haroya.road.catalog.fixture.CardBundles.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.support.IntegrationTest;
import com.haroya.road.support.QueryContracts;
import com.haroya.road.support.TestS3;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class CatalogTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  @Autowired Catalog catalog;
  @Autowired TestS3 s3;
  @Autowired JdbcTemplate jdbc;
  @Autowired QueryContracts queries;
  @LocalServerPort int port;

  @AfterEach
  void clear() {
    for (String code : List.of("Q1", "Q7", "Q71"))
      jdbc.update("delete from catalog_cards where code=?", code);
  }

  private void load(Map<String, byte[]> files) throws Exception {
    catalog.load(new ByteArrayInputStream(zip(files)));
  }

  private HttpResponse<String> get(String path, String... headers) throws Exception {
    var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    if (headers.length > 0) request.headers(headers);
    try (var client = HttpClient.newHttpClient()) {
      return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
  }

  private JsonNode shown() throws Exception {
    return JSON.readTree(get("/api/catalog").body()).get("cards");
  }

  @Test
  void aCardIsShownOnlyWhileItIsOpen() throws Exception {
    load(files("Q1", "北浜駅", 0x336699));
    assertThat(shown()).isEmpty();
    assertThat(catalog.publish(List.of("Q1", "Q404"))).isOne();
    assertThat(catalog.publish(List.of("Q1"))).isZero();

    var listed = queries.capture("catalog-list", () -> get("/api/catalog")).value();
    var card = JSON.readTree(listed.body()).get("cards").get(0);
    assertThat(card.get("name").asString()).isEqualTo("北浜駅");
    assertThat(card.get("stations").get(0).asString()).isEqualTo("s000044");
    String tag = listed.headers().firstValue("ETag").orElseThrow();
    assertThat(get("/api/catalog", "If-None-Match", tag).statusCode()).isEqualTo(304);

    String cover = "/api/catalog/Q1/" + card.get("cover").asString();
    var found = queries.capture("catalog-photo", () -> get(cover)).value();
    assertThat(found.statusCode()).isEqualTo(302);
    try (var client = HttpClient.newHttpClient()) {
      var photo =
          client.send(
              HttpRequest.newBuilder(
                      URI.create(found.headers().firstValue("Location").orElseThrow()))
                  .build(),
              HttpResponse.BodyHandlers.ofByteArray());
      assertThat(photo.body()).isEqualTo(jpeg(74, 160, 0x336699));
    }
    assertThat(get("/api/catalog/Q2/" + card.get("cover").asString()).statusCode()).isEqualTo(404);

    assertThat(catalog.withdraw(List.of("Q1"))).isOne();
    assertThat(shown()).isEmpty();
    assertThat(get(cover).statusCode()).isEqualTo(404);
    assertThat(catalog.publish(List.of("Q1"))).isOne();
    assertThat(shown()).hasSize(1);
  }

  @Test
  void anEditStaysHiddenUntilItIsOpened() throws Exception {
    load(files("Q1", "まえ", 0x111111));
    catalog.publish(List.of("Q1"));
    load(files("Q1", "あと", 0x222222));
    assertThat(shown().get(0).get("name").asString()).isEqualTo("まえ");
    assertThat(catalog.discard(List.of("Q1"))).isOne();
    assertThat(shown().get(0).get("name").asString()).isEqualTo("まえ");
    load(files("Q1", "あと", 0x222222));
    catalog.publish(List.of("Q1"));
    assertThat(shown().get(0).get("name").asString()).isEqualTo("あと");
  }

  @Test
  void aDiscardedCardLeavesNoPhotoBehind() throws Exception {
    load(files("Q7", "北浜駅", 0x336699));
    load(files("Q71", "別の駅", 0x336699));
    assertThat(s3.keys("cards/catalog/Q7/")).hasSize(2);
    assertThat(catalog.discard(List.of("Q7"))).isOne();
    assertThat(catalog.entries()).hasSize(1);
    assertThat(s3.keys("cards/catalog/Q7/")).isEmpty();
    assertThat(s3.keys("cards/catalog/Q71/")).hasSize(2);
    catalog.discard(List.of("Q71"));
  }

  private static Arguments refused(String reason, Map<String, byte[]> files) {
    return Arguments.of(reason, files);
  }

  private static Map<String, byte[]> with(String name, byte[] bytes) {
    var files = files("Q1", "北浜駅", 0);
    files.put(name, bytes);
    return files;
  }

  private static Map<String, byte[]> without(String name) {
    var files = files("Q1", "北浜駅", 0);
    files.remove(name);
    return files;
  }

  private static Map<String, byte[]> edited(String from, String to) {
    String card = card("Q1", "北浜駅");
    assertThat(card).contains(from);
    return with("cards.json", ("[" + card.replace(from, to) + "]").getBytes(UTF_8));
  }

  static Stream<Arguments> refusedBundles() {
    var late = new LinkedHashMap<String, byte[]>();
    late.put("Q1.jpg", jpeg(96, 72, 0));
    late.putAll(files("Q1", "北浜駅", 0));
    String card = card("Q1", "北浜駅");
    return Stream.of(
        refused("first", late),
        refused("missing photo", without("Q1.jpg")),
        refused("missing photo", without("Q1-front.jpg")),
        refused("unexpected file", with("Q2.jpg", jpeg(96, 72, 0))),
        refused("photo size", with("Q1-front.jpg", jpeg(96, 72, 0))),
        refused("damaged photo", with("Q1.jpg", "photo".getBytes(UTF_8))),
        refused("file size", with("Q1.jpg", new byte[1_500_001])),
        refused("cards.json", edited("\"lat\"", "\"height\":1,\"lat\"")),
        refused("id", with("cards.json", ("[" + card + "," + card + "]").getBytes(UTF_8))),
        refused("name", edited("北浜駅", "あ".repeat(15))),
        refused("stations", edited("s000044", "44")),
        refused("place", edited("43.9584", "4.39")),
        refused("photo", edited("https://", "http://")),
        refused("photo", edited("Public domain", "CC BY 4.0")));
  }

  @ParameterizedTest(name = "{0} {index}")
  @MethodSource("refusedBundles")
  void aBundleWithAMistakeChangesNothing(String reason, Map<String, byte[]> files) {
    assertThatThrownBy(() -> load(files))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(reason);
    assertThat(catalog.entries()).isEmpty();
  }
}
