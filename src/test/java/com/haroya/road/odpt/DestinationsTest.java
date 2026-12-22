package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.odpt.StationData.Destination;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

class DestinationsTest {
  @Test
  void aTrainThatEndsOnAnotherCompanyStillHasItsStation() {
    var mapper = JsonMapper.builder().build();
    var stored =
        mapper.readValue(
            "{\"code\":\"odpt.Station:Toei.Shinjuku.Motoyawata\",\"stationId\":null}",
            Destination.class);
    assertThat(stored.stationId()).isEqualTo("s003449");
    assertThat(new Destination("odpt.Station:Odakyu.Odawara.Shinjuku", "s003700").stationId())
        .isEqualTo("s003700");
    assertThat(new Destination("odpt.Station:Nowhere.Line.Station", null).stationId()).isNull();
  }

  @Test
  void everyDestinationIsAStationOnTheMap() throws Exception {
    var known =
        new ClassPathResource("flag-stations.tsv")
            .getContentAsString(StandardCharsets.UTF_8)
            .lines()
            .filter(line -> !line.startsWith("#"))
            .map(line -> line.split("\t")[0])
            .collect(Collectors.toSet());
    var rows =
        new ClassPathResource("odpt-destinations.tsv")
            .getContentAsString(StandardCharsets.UTF_8)
            .lines()
            .filter(line -> !line.startsWith("#"))
            .map(line -> line.split("\t"))
            .toList();
    assertThat(rows).hasSize(158).allSatisfy(row -> assertThat(known).contains(row[1]));
  }
}
