package com.haroya.road.odpt;

import static com.haroya.road.odpt.OdptRelayTest.NOW;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class FeedAccuracyTest {
  private final JsonMapper mapper = JsonMapper.builder().build();

  private TrainBoard board(String provider, String stops, String... trains) throws IOException {
    var operators = Operator.select(mapper, provider, "");
    var op = operators.getFirst();
    var index = new StationIndex(operators);
    var links = index.link(op, mapper.readTree("[" + stops + "]").values().stream().toList());
    var batch =
        TrainBoard.parse(
            op,
            links,
            mapper.readTree("[" + String.join(",", trains) + "]").values().stream().toList(),
            NOW);
    return TrainBoard.combine("", List.of(batch.value()), NOW, false, List.of());
  }

  private static String track(String name, String a, String b) {
    return """
        {"owl:sameAs":"odpt.Railway:%s","odpt:stationOrder":[
        {"odpt:station":"A","odpt:stationTitle":{"ja":"%s"}},
        {"odpt:station":"B","odpt:stationTitle":{"ja":"%s"}}]}
        """
        .formatted(name, a, b);
  }

  private static String train(String name, String fields) {
    return """
        {"odpt:railway":"odpt.Railway:%s","odpt:fromStation":"A","odpt:trainNumber":"0123",
        "dc:date":"%s"%s}
        """
        .formatted(name, NOW, fields);
  }

  @Test
  void parallelServicesKeepSourceAndOnlyUseTheirOwnTracks() throws IOException {
    String rapid = "JR-East.SobuRapid";
    String shonan = "JR-East.ShonanShinjuku";
    String local = "JR-East.ChuoSobuLocal";
    String tracks =
        String.join(
            ",",
            track(rapid, "津田沼", "稲毛"),
            track(shonan, "武蔵小杉", "西大井"),
            track(local, "津田沼", "稲毛"));
    String segment = ",\"odpt:toStation\":\"B\"";
    var result =
        board(
            "JR-East",
            tracks,
            train(rapid, segment),
            train(shonan, segment),
            train(local, segment),
            train("JR-East.Unknown", ""),
            train(rapid, segment));
    assertThat(result.items())
        .extracting(TrainBoard.Train::line)
        .containsExactly("a82a9e1f92", "a401a26458");
    JsonNode counts = mapper.valueToTree(result).path("dropped");
    assertThat(counts.path("nonAdjacent").asInt()).isOne();
    assertThat(counts.path("unknownRailway").asInt()).isOne();
    assertThat(counts.path("duplicate").asInt()).isOne();
  }

  @Test
  void sharedStationNeedsUniqueSegment() throws IOException {
    String line = "JR-East.SaikyoKawagoe";
    var result =
        board(
            "JR-East",
            track(line, "大宮", "日進"),
            train(line, ""),
            train(line, ",\"odpt:toStation\":\"B\""));
    assertThat(result.items()).extracting(TrainBoard.Train::line).containsExactly("d31c35ddc0");
    assertThat(mapper.valueToTree(result).at("/dropped/ambiguous").asInt()).isOne();
  }

  @Test
  void sourceFieldsAndUnknownTypeSurvive() throws IOException {
    String line = "JR-East.ChuoRapid";
    var result =
        board(
            "JR-East",
            track(line, "高尾", "西八王子"),
            train(
                line,
                """
        ,"odpt:trainType":"odpt.TrainType:JR-East.Future","odpt:carComposition":12,
        "odpt:railDirection":"west","odpt:viaRailway":["other","last"],
        "dct:valid":"2026-12-21T18:04:59Z"
        """));
    var row = mapper.valueToTree(result).at("/items/0");
    assertThat(row.hasNonNull("kind")).isFalse();
    assertThat(row.path("trainType").asString()).isEqualTo("odpt.TrainType:JR-East.Future");
    assertThat(row.path("railway").asString()).isEqualTo("odpt.Railway:" + line);
    assertThat(row.path("railDirection").asString()).isEqualTo("west");
    assertThat(row.path("viaRailway")).isEqualTo(mapper.readTree("[\"other\",\"last\"]"));
    assertThat(row.path("carComposition").asInt()).isEqualTo(12);
    assertThat(row.path("providerValidUntil").asString())
        .isEqualTo(NOW.plusSeconds(300).toString());
    assertThat(result.items().getFirst().validUntil()).isEqualTo(NOW.plusSeconds(180));
  }

  @Test
  void specialRapidsDoNotDefaultToLocal() throws IOException {
    String line = "JR-East.ChuoRapid";
    var result =
        board(
            "JR-East",
            track(line, "高尾", "西八王子"),
            train(line, ",\"odpt:trainType\":\"ChuoSpecialRapid\""),
            train(line, ",\"odpt:trainType\":\"SpecialRapid\""),
            train(line, ",\"odpt:trainType\":\"OmeSpecialRapid\""));
    assertThat(result.items())
        .extracting(TrainBoard.Train::kind)
        .containsExactly("中央特快", "特別快速", "青梅特快");
  }

  @Test
  void keikyuExcludesSengakuji() throws IOException {
    String line = "Keikyu.Main";
    String segment = train(line, ",\"odpt:toStation\":\"B\"");
    assertThat(board("Keikyu", track(line, "品川", "泉岳寺"), segment).items()).isEmpty();
    assertThat(board("Keikyu", track(line, "品川", "北品川"), segment).items()).hasSize(1);
  }

  @Test
  void datesAreIsolatedAndBothValidityKeysConstrainOnlyTheirOwnRow() throws IOException {
    String line = "Toei.Shinjuku";
    var result =
        board(
            "Toei",
            track(line, "篠崎", "瑞江"),
            train(line, ",\"dct:valid\":\"broken\""),
            train(line, ",\"dct:valid\":\"" + NOW + "\""),
            train(line, "").replace(NOW.toString(), NOW.plusMillis(30001).toString()),
            train(
                line,
                ",\"dct:valid\":\""
                    + NOW.plusSeconds(10)
                    + "\",\"dc:valid\":\""
                    + NOW.plusSeconds(40)
                    + "\""),
            train(
                line,
                ",\"dc:valid\":\""
                    + NOW.plusSeconds(20)
                    + "\",\"dct:valid\":\""
                    + NOW.plusSeconds(30)
                    + "\""));
    assertThat(result.items())
        .extracting(TrainBoard.Train::validUntil)
        .containsExactly(NOW.plusSeconds(10), NOW.plusSeconds(20));
    assertThat(result.validUntil()).isEqualTo(NOW.plusSeconds(20));
  }

  @Test
  void countsCoverEveryInputIncludingOverflowAndUnmappedStations() throws IOException {
    String name = "Toei.Shinjuku";
    var trains =
        IntStream.range(0, 2001)
            .mapToObj(i -> train(name, "").replace("0123", Integer.toString(i)))
            .collect(Collectors.toCollection(ArrayList::new));
    trains.add(trains.getFirst());
    trains.add(train(name, ",\"odpt:toStation\":\"C\""));
    trains.add(train(name, "").replace("\"A\"", "\"C\""));
    trains.add(train(name, ",\"dct:valid\":\"" + NOW + "\""));
    trains.add(train(name, ",\"dct:valid\":\"bad\""));
    var result = board("Toei", track(name, "篠崎", "瑞江"), trains.toArray(String[]::new));
    assertThat(result.complete()).isFalse();
    assertThat(result.items()).hasSize(2000);
    assertThat(result.dropped())
        .isEqualTo(
            Map.of(
                "invalidDate",
                1,
                "expired",
                1,
                "duplicate",
                1,
                "limit",
                1,
                "unknownFrom",
                1,
                "unknownTo",
                1));
    assertThat(
            result.items().size()
                + result.dropped().values().stream().mapToInt(Integer::intValue).sum())
        .isEqualTo(trains.size());
  }

  @Test
  void malformedToStationCannotBecomeANearbyReport() throws IOException {
    String name = "Toei.Shinjuku";
    var result = board("Toei", track(name, "篠崎", "瑞江"), train(name, ",\"odpt:toStation\":[\"B\"]"));
    assertThat(result.items()).isEmpty();
    assertThat(result.dropped()).containsEntry("unknownTo", 1);
  }

  @Test
  void noticeCountsAndExpiryAreIndependentOfRailwayFanout() throws IOException {
    var jr = Operator.select(mapper, "JR-East", "").getFirst();
    var rows =
        mapper.readTree(
            """
      [{"odpt:railway":"odpt.Railway:JR-East.Unknown","odpt:trainInformationText":{"ja":"不明"}},
       {"odpt:railway":"odpt.Railway:JR-East.Takasaki","odpt:trainInformationText":{"ja":"平常運転"}},
       {"odpt:railway":"odpt.Railway:JR-East.Takasaki","odpt:trainInformationText":{"ja":"古い"},"dct:valid":"2026-12-21T17:59:59Z"},
       {"odpt:trainInformationText":{"ja":"不正"},"dc:date":"invalid"},
       {"odpt:trainInformationText":{"ja":"全線"},"dct:valid":"2026-12-21T19:00:00Z"}]
      """);
    var batch = NoticeBatch.parse(jr, List.copyOf(rows.values()), NOW, NOW.plusSeconds(900));
    assertThat(batch.unmapped()).isOne();
    assertThat(batch.invalidDates()).isOne();
    assertThat(batch.items())
        .hasSize(3)
        .allSatisfy(item -> assertThat(item.validUntil()).isEqualTo(NOW.plusSeconds(600)));
    assertThat(batch.items())
        .extracting(OdptRelay.Notice::line)
        .containsExactlyInAnyOrder("6ee70003d3", "c202b13d51", null);
    assertThat(NoticeBatch.parse(jr, List.copyOf(rows.values()), NOW, NOW.plusSeconds(1)).items())
        .allSatisfy(item -> assertThat(item.validUntil()).isEqualTo(NOW.plusSeconds(1)));
  }

  @Test
  void conflictingStationCodesNeverDependOnStationOrder() throws IOException {
    String name = "Toei.Shinjuku";
    for (String track : List.of(track(name, "篠崎", "瑞江"), track(name, "瑞江", "篠崎"))) {
      var result = board("Toei", track.replace("\"B\"", "\"A\""), train(name, ""));
      assertThat(result.items()).isEmpty();
    }
  }

  @Test
  void oldRouteCandidatesAreFilteredInBothOrders() throws IOException {
    var op = Operator.select(mapper, "JR-East", "").getFirst();
    var stops = Map.of("A", "s003681", "B", "s004047");
    var local = new StationIndex.Line("02e44a031f", stops);
    var rapid = new StationIndex.Line("a82a9e1f92", stops);
    String railway = "odpt.Railway:JR-East.SobuRapid";
    for (var lines : List.of(List.of(local, rapid), List.of(rapid, local))) {
      var links = new StationIndex.Links(Map.of(railway, lines), Map.of());
      assertThat(TrainRoute.resolve(op, links, railway, "A", "").line()).isEqualTo(rapid.id());
    }
  }

  @ParameterizedTest
  @CsvSource({"15,180", "60,180", "90,180", "120,240", "150,300", "151,300", "2147483647,300"})
  void lifetimeCoversTwoIntervalsWithinBounds(int frequency, int lifetime) throws IOException {
    String name = "Toei.Shinjuku";
    var result =
        board("Toei", track(name, "篠崎", "瑞江"), train(name, ",\"odpt:frequency\":" + frequency));
    assertThat(result.items().getFirst().validUntil()).isEqualTo(NOW.plusSeconds(lifetime));
    assertThat(result.validUntil()).isEqualTo(NOW.plusSeconds(lifetime));
  }

  @Test
  void accessEndTruncatesPositionBeforeNextRefresh() throws IOException {
    var op = Operator.select(mapper, "JR-East", "").getFirst();
    String name = "JR-East.ChuoRapid";
    var links =
        new StationIndex(List.of(op)).link(op, List.of(mapper.readTree(track(name, "高尾", "西八王子"))));
    var rows = List.of(mapper.readTree(train(name, "")));
    var end = NOW.plusSeconds(15);
    var batch = TrainBoard.parse(op, links, rows, NOW, end).value();
    assertThat(batch.items().getFirst().validUntil()).isEqualTo(end);
    assertThat(TrainBoard.combine("", List.of(batch), end.minusNanos(1), false, List.of()).items())
        .hasSize(1);
    assertThat(TrainBoard.combine("", List.of(batch), end, false, List.of()).items()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 30})
  void clockSkewUsesReceiptTimeForPositionDelayServiceDayAndNotice(int seconds) throws IOException {
    var ahead = NOW.plusSeconds(seconds);
    String name = "Toei.Shinjuku";
    var result =
        board(
            "Toei",
            track(name, "篠崎", "瑞江"),
            train(name, ",\"odpt:delay\":60").replace(NOW.toString(), ahead.toString()));
    assertThat(result.items()).hasSize(1);
    var item = result.items().getFirst();
    assertThat(item.positionAt()).isEqualTo(NOW);
    assertThat(item.delayAt()).isEqualTo(NOW);
    assertThat(item.serviceDay()).isEqualTo("2026-12-21");
    assertThat(item.validUntil()).isEqualTo(NOW.plusSeconds(180));
    var rows =
        mapper.readTree(
            """
      [{"odpt:trainInformationText":{"ja":"試験"},"dc:date":"%s"},
       {"odpt:trainInformationText":{"ja":"除外"},"dc:date":"%s"}]
      """
                .formatted(ahead, NOW.plusMillis(30001)));
    var op = Operator.select(mapper, "Toei", "").getFirst();
    var parsed = NoticeBatch.parse(op, List.copyOf(rows.values()), NOW, NOW.plusSeconds(600));
    assertThat(parsed.items()).extracting(OdptRelay.Notice::date).containsExactly(NOW);
    assertThat(parsed.invalidDates()).isOne();
  }

  @Test
  void nextUpdateUsesTheEarliestIndividualDeadlineRegardlessOfBatchOrder() {
    var early = new TrainBoard.Batch(NOW, NOW.plusSeconds(120), 90, false, List.of(), Map.of());
    var later =
        new TrainBoard.Batch(
            NOW.plusSeconds(20), NOW.plusSeconds(140), 60, false, List.of(), Map.of());
    for (var batches : List.of(List.of(early, later), List.of(later, early))) {
      var result = TrainBoard.combine("", batches, NOW.plusSeconds(25), false, List.of());
      assertThat(mapper.valueToTree(result).path("nextUpdateAt").asString())
          .isEqualTo(NOW.plusSeconds(80).toString());
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"180.5", "\"180\"", "86401", "-1", "4294967296"})
  void delayMustBeIntegerSeconds(String value) throws IOException {
    String name = "Toei.Shinjuku";
    var result = board("Toei", track(name, "篠崎", "瑞江"), train(name, ",\"odpt:delay\":" + value));
    assertThat(result.items().getFirst().delaySeconds()).isNull();
  }
}
