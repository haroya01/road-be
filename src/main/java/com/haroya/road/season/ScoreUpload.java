package com.haroya.road.season;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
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
    var distance = number(values.path("distance"), 100_000, 1);
    int stations = number(values.path("stations"), 10_000, 0).intValueExact();
    var dayDistance = number(values.path("dayDistance"), 5_000, 1);
    int dayLines = number(values.path("dayLines"), 1_000, 0).intValueExact();
    int prefectures = number(values.path("prefectures"), 47, 0).intValueExact();
    int total = number(body.path("allTimeStations"), 10_000, 0).intValueExact();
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
    if (!input.isString() || input.asString().length() != 7) throw SeasonError.MONTH.exception();
    try {
      YearMonth month = YearMonth.parse(input.asString());
      if (month.getYear() < 1 || month.isAfter(YearMonth.from(today)))
        throw SeasonError.MONTH.exception();
      if (Season.closed(month, today)) throw SeasonError.CLOSED.exception();
      return month;
    } catch (DateTimeParseException e) {
      throw SeasonError.MONTH.exception();
    }
  }

  private static BigDecimal number(JsonNode input, int max, int scale) {
    if (!input.isNumber() || !Double.isFinite(input.doubleValue()))
      throw SeasonError.VALUE.exception();
    var value = input.decimalValue();
    if (value.signum() < 0
        || value.compareTo(BigDecimal.valueOf(max)) > 0
        || value.stripTrailingZeros().scale() > scale) throw SeasonError.VALUE.exception();
    return value.setScale(scale);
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
