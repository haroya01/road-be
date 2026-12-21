package com.haroya.road.season;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.LinkedHashSet;
import java.util.List;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

record ScoreUpload(
    YearMonth month,
    BigDecimal distance,
    int stations,
    BigDecimal dayDistance,
    int dayLines,
    int prefectures,
    int allTimeStations,
    @Nullable List<String> completedQuests) {

  static ScoreUpload from(JsonNode body, LocalDate today) {
    var month = openMonth(body.path("month"), today);
    var values = body.path("values");
    if (values.size() != 5) throw SeasonError.VALUE.exception();
    var distance = ScoreCategory.DISTANCE.read(values);
    int stations = ScoreCategory.STATIONS.read(values).intValueExact();
    var dayDistance = ScoreCategory.DAY_DISTANCE.read(values);
    int dayLines = ScoreCategory.DAY_LINES.read(values).intValueExact();
    int prefectures = ScoreCategory.PREFECTURES.read(values).intValueExact();
    int total = ScoreCategory.ALL_TIME.read(body).intValueExact();
    if (dayDistance.compareTo(distance) > 0 || prefectures > stations || stations > total) {
      throw SeasonError.VALUE.exception();
    }
    return new ScoreUpload(
        month,
        distance,
        stations,
        dayDistance,
        dayLines,
        prefectures,
        total,
        completed(body.path("completedQuests")));
  }

  private static YearMonth openMonth(JsonNode input, LocalDate today) {
    if (!input.isString()) throw SeasonError.MONTH.exception();
    var month = Season.parseMonth(input.asString(), YearMonth.from(today));
    if (Season.closed(month, today)) throw SeasonError.CLOSED.exception();
    return month;
  }

  private static @Nullable List<String> completed(JsonNode input) {
    if (input.isMissingNode()) return null;
    if (!input.isArray() || input.size() > 3) throw SeasonError.COMPLETIONS.exception();
    var ids = new LinkedHashSet<String>();
    for (var id : input) {
      if (!id.isString() || !ids.add(id.asString())) throw SeasonError.COMPLETIONS.exception();
    }
    return List.copyOf(ids);
  }
}
