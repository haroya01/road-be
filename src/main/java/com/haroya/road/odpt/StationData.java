package com.haroya.road.odpt;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

@Entity
@Table(name = "odpt_station_imports")
class StationRun {
  @Id String operatorId;
  boolean challenge;
  int stations;
  int surveys;
  int timetables;
  int skipped;
  int changed;
  Instant stationsFetchedAt;
  Instant surveysFetchedAt;
  Instant timetablesFetchedAt;
}

@Entity
@Table(name = "odpt_station_info")
class StationData {
  @Id String code;
  String operatorId;
  String stationId;
  String serviceDay;
  String revision;

  @Column(columnDefinition = "mediumtext")
  String payload;

  record Source(String credit, String terms, Instant updated, LocalDate issued) {}

  record Exits(String operator, Source source, List<String> codes) {}

  record Survey(
      String operator,
      Source source,
      List<String> railways,
      int year,
      int journeys,
      boolean includeAlighting) {}

  record Destination(String code, String stationId) {
    Destination {
      if (stationId == null) stationId = Destinations.station(code);
    }
  }

  record Departure(String time, int dayOffset, String trainType, List<Destination> destinations) {
    int minute() {
      return dayOffset * 1440
          + Integer.parseInt(time, 0, 2, 10) * 60
          + Integer.parseInt(time, 3, 5, 10);
    }
  }

  record Timetable(
      String operator,
      Source source,
      String line,
      String railway,
      String direction,
      List<Departure> departures,
      List<String> numbers,
      List<Integer> origins) {}
}
