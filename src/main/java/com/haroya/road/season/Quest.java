package com.haroya.road.season;

import org.jspecify.annotations.Nullable;

record Quest(
    String id,
    String title,
    @Nullable String note,
    String kind,
    @Nullable String target,
    @Nullable Integer count) {
  boolean validFor(String month) {
    if (id.isBlank() || title.isBlank()) return false;
    return switch (kind) {
      case "rideLine", "visitStation", "visitPrefecture", "rideOperator" ->
          target != null && !target.isBlank() && count == null;
      case "visitStations", "distance" ->
          target == null
              && count != null
              && count > 0
              && !(kind.equals("visitStations") && winter(month));
      default -> false;
    };
  }

  static boolean winter(String month) {
    return month.equals("2026-12") || month.equals("2027-01");
  }
}
