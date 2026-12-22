package com.haroya.road.riders;

enum RideBand {
  EARLY("early", 7 * 60),
  MORNING("morning", 10 * 60),
  DAY("day", 16 * 60),
  EVENING("evening", 20 * 60),
  NIGHT("night", 27 * 60);

  final String id;
  private final int end;

  RideBand(String id, int end) {
    this.id = id;
    this.end = end;
  }

  static RideBand of(int minute) {
    for (var band : values()) if (minute < band.end) return band;
    return NIGHT;
  }

  static boolean known(String id) {
    for (var band : values()) if (band.id.equals(id)) return true;
    return false;
  }
}
