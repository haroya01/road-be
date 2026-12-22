package com.haroya.road.flag;

import java.time.Instant;
import java.util.Map;
import java.util.regex.Pattern;

record Alight(String station, String line, String ride, long time, boolean verified) {
  private static final Pattern UUID_FORMAT =
      Pattern.compile("(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");

  enum Validation {
    VALID,
    MISSING,
    TOO_MANY,
    UNVERIFIED,
    UNKNOWN_STATION,
    WRONG_LINE,
    INVALID_RIDE,
    NON_POSITIVE_TIME,
    FUTURE_TIME
  }

  Alight atMost(Instant now) {
    return time > now.toEpochMilli()
        ? new Alight(station, line, ride, now.toEpochMilli(), verified)
        : this;
  }

  static Validation validate(Alight input, Map<String, Station> stations, Instant now) {
    if (input == null) {
      return Validation.MISSING;
    }
    if (!input.verified) {
      return Validation.UNVERIFIED;
    }
    Station stop = input.station == null ? null : stations.get(input.station);
    if (stop == null) {
      return Validation.UNKNOWN_STATION;
    }
    if (input.line == null || !stop.lines().contains(input.line)) {
      return Validation.WRONG_LINE;
    }
    if (input.ride == null || !UUID_FORMAT.matcher(input.ride).matches()) {
      return Validation.INVALID_RIDE;
    }
    if (input.time <= 0) {
      return Validation.NON_POSITIVE_TIME;
    }
    return input.time > now.plusSeconds(60).toEpochMilli()
        ? Validation.FUTURE_TIME
        : Validation.VALID;
  }
}
