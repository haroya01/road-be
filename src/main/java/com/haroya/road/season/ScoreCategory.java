package com.haroya.road.season;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

enum ScoreCategory {
  DISTANCE("distance", 100_000, 1),
  STATIONS("stations", 10_000, 0),
  DAY_DISTANCE("dayDistance", 5_000, 1),
  DAY_LINES("dayLines", 1_000, 0),
  PREFECTURES("prefectures", 47, 0),
  ALL_TIME("allTimeStations", 10_000, 0);

  final String field;
  private final int max;
  private final int scale;

  ScoreCategory(String field, int max, int scale) {
    this.field = field;
    this.max = max;
    this.scale = scale;
  }

  static ScoreCategory parse(@Nullable String category) {
    for (var item : values()) if (item.field.equals(category)) return item;
    throw SeasonError.CATEGORY.exception();
  }

  BigDecimal read(JsonNode object) {
    var input = object.path(field);
    if (!input.isNumber() || !Double.isFinite(input.doubleValue()))
      throw SeasonError.VALUE.exception();
    return validate(input.decimalValue());
  }

  Number comparison(BigDecimal raw) {
    var value = validate(raw);
    if (scale == 0) return value.intValueExact();
    return value;
  }

  private BigDecimal validate(BigDecimal value) {
    if (value.signum() < 0
        || value.compareTo(BigDecimal.valueOf(max)) > 0
        || value.stripTrailingZeros().scale() > scale) throw SeasonError.VALUE.exception();
    return value.setScale(scale);
  }
}
