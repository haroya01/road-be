package com.haroya.road.riders;

import com.haroya.road.common.ApiException;
import com.haroya.road.riders.Pieces.Grade;
import java.util.List;

enum RideInput {
  OBSERVED("observed_piece"),
  SURVEY("survey");

  static final String TICKET = "X-Observed-Ticket";
  private static final List<String> DAYS = List.of("weekday", "saturday", "holiday");
  private final String error;

  RideInput(String error) {
    this.error = error;
  }

  ApiException bad() {
    return ApiException.badRequest(error);
  }

  static int dayOrder(String day) {
    return DAYS.indexOf(day);
  }

  String dayKind(String day) {
    if (day == null || !DAYS.contains(day)) throw bad();
    return day;
  }

  Grade grade(String name, String basis) {
    if (name == null && basis == null) return new Grade("", "");
    if (name == null
        || basis == null
        || !(basis.equals("rider") || basis.equals("pattern"))
        || name.isEmpty()
        || !name.equals(name.strip())
        || name.codePointCount(0, name.length()) > 32
        || name.codePoints().anyMatch(Character::isISOControl)) throw bad();
    return new Grade(name, basis);
  }
}
