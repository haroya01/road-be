package com.haroya.road.flag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class StationTest {
  private static Map<String, Station> stations;

  @BeforeAll
  static void load() throws IOException {
    stations = Station.load();
  }

  @Test
  void catalogIncludesBothPiersAndAllServingLines() {
    assertThat(stations).hasSize(9017).containsKeys("miyajima-pier", "miyajimaguchi-pier");
    assertThat(stations.get("miyajima-pier").name()).isEqualTo("宮島桟橋");
    assertThat(stations.get("miyajima-pier").lines()).containsExactly("jr-miyajima");
    assertThat(stations.get("s002914").lines()).hasSize(11).contains("5a5e770ad0", "f22aa0a398");
    assertThat(stations.values())
        .allSatisfy(
            s -> {
              assertThat(s.name()).isNotBlank();
              assertThat(s.lines()).isNotEmpty().doesNotContain("");
            });
  }

  @Test
  void catalogMatchesAllExportedMapRows() throws Exception {
    try (var input = Station.class.getResourceAsStream("/flag-stations.tsv")) {
      String tsv = new String(input.readAllBytes(), StandardCharsets.UTF_8);
      assertThat(
              tsv.lines().takeWhile(line -> line.startsWith("#")).collect(Collectors.joining("\n")))
          .contains("ODbL", "OpenStreetMap contributors", "国土交通省", "広島電鉄", "宮島航路");
      String rows =
          tsv.lines()
              .filter(line -> !line.startsWith("#"))
              .collect(Collectors.joining("\n", "", "\n"));
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(rows.getBytes(StandardCharsets.UTF_8));
      assertThat(HexFormat.of().formatHex(digest))
          .isEqualTo("77f1d08df364f2984737528b46ecb20531aaa46dd1e1c547c61f5647f310f5d1");
    }
  }

  @ParameterizedTest
  @CsvSource({
    "s005096, 鎌倉高校前, 673.553665, 0.001",
    "s004475, 小田栄, 29874.782768, 0.03",
    "s005047, 上大井, 30021.378648, 0.03",
    "s000375, 小幌, 813367.843051, 20"
  })
  void distanceFromKoshigoeApproximatesWgs84Geodesic(
      String id, String name, double meters, double tolerance) {
    Station origin = stations.get("s005093");
    Station other = stations.get(id);
    assertThat(other.name()).isEqualTo(name);
    assertThat(origin.metersTo(other)).isCloseTo(meters, within(tolerance));
    assertThat(origin.metersTo(other)).isEqualTo(other.metersTo(origin));
  }
}
