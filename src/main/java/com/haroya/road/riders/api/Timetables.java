package com.haroya.road.riders.api;

import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

public interface Timetables {
  record Line(
      String id,
      String owner,
      String name,
      long pieces,
      long rides,
      long undecided,
      LocalDate last,
      boolean dated,
      boolean open) {}

  record Stop(String id, String name, long pieces, long surveyed) {}

  record Departure(int minute, int days, @Nullable String grade) {}

  record Surveyed(
      int minute,
      int days,
      @Nullable String grade,
      int shown,
      boolean hidden,
      boolean edited,
      int key,
      String keyGrade) {}

  record Edit(String line, String station, String toward, String day, int minute, String grade) {}

  record Band(String id, String state, @Nullable Integer perHour) {}

  record Direction(
      String toward,
      String towardId,
      String day,
      int days,
      List<Band> bands,
      List<Departure> collected,
      List<Surveyed> surveyed) {}

  int neededDays();

  List<Line> lines();

  List<Stop> stops(String line);

  List<Direction> directions(String line, String station);

  boolean open(String line);

  boolean close(String line);

  boolean hide(Edit edit);

  boolean fix(Edit edit, int minute);

  boolean undo(Edit edit);
}
