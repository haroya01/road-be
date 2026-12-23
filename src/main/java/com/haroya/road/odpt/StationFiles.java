package com.haroya.road.odpt;

import com.haroya.road.odpt.StationData.Departure;
import com.haroya.road.odpt.StationData.Destination;
import com.haroya.road.odpt.StationData.Exits;
import com.haroya.road.odpt.StationData.Source;
import com.haroya.road.odpt.StationData.Survey;
import com.haroya.road.odpt.StationData.Timetable;
import com.haroya.road.odpt.StationMatch.Stop;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

final class StationFiles {
  private static final java.util.regex.Pattern TIME =
      java.util.regex.Pattern.compile("(?:[01][0-9]|2[0-6]):[0-5][0-9]");
  private static final int TIMETABLE_FORMAT = 2;

  private record Entry(Departure departure, String number, boolean origin) {}

  private final ObjectMapper mapper;
  private final StationMatch match;
  private final String operator;
  private final Consumer<StationData> save;
  private final Map<String, Stop> stops = new HashMap<>();
  private final Set<String> codes = new HashSet<>();
  private int skipped;

  StationFiles(ObjectMapper mapper, Operator provider, Consumer<StationData> save)
      throws IOException {
    this.mapper = mapper;
    this.operator = provider.id();
    this.save = save;
    match = new StationMatch(provider);
  }

  void read(Path root, StationRun run) throws IOException {
    run.stations = read(root, "Station", run.stations);
    if (run.stations > 0) require(!stops.isEmpty());
    run.surveys = read(root, "PassengerSurvey", run.surveys);
    run.timetables = read(root, "StationTimetable", run.timetables);
    run.skipped = skipped;
  }

  private int read(Path root, String kind, int previous) throws IOException {
    var reader = mapper.reader().without(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    try (var stream = java.nio.file.Files.newInputStream(root.resolve(kind + ".json"));
        var parser = mapper.createParser(stream)) {
      require(parser.nextToken() == JsonToken.START_ARRAY);
      int count = 0;
      int misses = skipped;
      while (parser.nextToken() != JsonToken.END_ARRAY) {
        count++;
        require(parser.currentToken() == JsonToken.START_OBJECT);
        JsonNode row = reader.readTree(parser);
        require(("odpt:" + kind).equals(text(row, "@type")));
        require(("odpt.Operator:" + operator).equals(text(row, "odpt:operator")));
        String code = text(row, "owl:sameAs");
        require(
            code.startsWith("odpt." + kind + ":" + operator + ".")
                && code.length() <= 255
                && codes.add(code));
        var stamp = OffsetDateTime.parse(text(row, "dc:date")).toInstant();
        var issued = row.hasNonNull("dct:issued") ? LocalDate.parse(text(row, "dct:issued")) : null;
        var source = new Source(match.credit(), match.terms(), stamp, issued);
        boolean linked =
            switch (kind) {
              case "Station" -> station(row, code, source);
              case "PassengerSurvey" -> survey(row, code, source);
              default -> timetable(row, code, source);
            };
        if (!linked) skipped++;
      }
      require(
          parser.nextToken() == null
              && count * 2L >= previous
              && (count == 0 || skipped - misses < count));
      return count;
    }
  }

  private boolean station(JsonNode row, String code, Source source) {
    var stop = match.find(row);
    if (stop == null) return false;
    stops.put(code, stop);
    var exits = strings(row, "odpt:exit");
    if (!exits.isEmpty()) store(code, stop, "Exits", source, new Exits(operator, source, exits));
    return true;
  }

  private boolean survey(JsonNode row, String code, Source source) {
    Stop stop = null;
    for (String station : strings(row, "odpt:station")) {
      var current = stops.get(station);
      if (current == null) continue;
      if (stop != null && !stop.id().equals(current.id())) return false;
      stop = current;
    }
    if (stop == null) return false;
    require(row.path("odpt:includeAlighting").isBoolean());
    var values = row.path("odpt:passengerSurveyObject");
    require(values.isArray() && !values.isEmpty());
    int year = 0;
    int journeys = 0;
    for (var value : values) {
      int y = integer(value, "odpt:surveyYear");
      int n = integer(value, "odpt:passengerJourneys");
      require(y >= 1900 && y <= 9999 && n >= 0);
      if (y > year) {
        year = y;
        journeys = n;
      }
    }
    store(
        code,
        stop,
        "Survey",
        source,
        new Survey(
            operator,
            source,
            strings(row, "odpt:railway"),
            year,
            journeys,
            row.path("odpt:includeAlighting").asBoolean()));
    return true;
  }

  private boolean timetable(JsonNode row, String code, Source source) {
    var stop = stops.get(text(row, "odpt:station"));
    if (stop == null || !stop.railway().equals(text(row, "odpt:railway"))) return false;
    String day =
        switch (text(row, "odpt:calendar")) {
          case "odpt.Calendar:Weekday" -> "Weekday";
          case "odpt.Calendar:SaturdayHoliday" -> "SaturdayHoliday";
          case "odpt.Calendar:Saturday" -> "Saturday";
          case "odpt.Calendar:Holiday" -> "Holiday";
          default -> null;
        };
    if (day == null) return false;
    String direction = text(row, "odpt:railDirection");
    var entries = row.path("odpt:stationTimetableObject");
    require(entries.isArray());
    var rows = new ArrayList<Entry>();
    for (var entry : entries) {
      String time = text(entry, "odpt:departureTime");
      require(TIME.matcher(time).matches());
      int hour = Integer.parseInt(time, 0, 2, 10) % 24;
      if (time.charAt(0) == '2' && hour < 3) time = "0" + hour + time.substring(2);
      rows.add(
          new Entry(
              new Departure(
                  time,
                  hour < 3 ? 1 : 0,
                  entry.path("odpt:trainType").asString(null),
                  strings(entry, "odpt:destinationStation").stream()
                      .map(this::destination)
                      .toList()),
              entry.path("odpt:trainNumber").asString(null),
              entry.path("odpt:isOrigin").asBoolean(false)));
    }
    if (rows.isEmpty()) return false;
    stop = toward(stop, rows);
    if (stop == null) return false;
    rows.sort(Comparator.comparingInt(item -> item.departure().minute()));
    var numbers = rows.stream().map(Entry::number).toList();
    store(
        code,
        stop,
        day,
        source,
        new Timetable(
            operator,
            source,
            stop.line(),
            stop.railway(),
            direction,
            rows.stream().map(Entry::departure).toList(),
            numbers.contains(null) ? null : numbers,
            IntStream.range(0, rows.size()).filter(i -> rows.get(i).origin()).boxed().toList()));
    return true;
  }

  private Stop toward(Stop stop, List<Entry> rows) {
    if (stop.lines().size() == 1) return stop;
    var trains = new HashMap<String, Integer>();
    for (var row : rows)
      for (var destination : row.departure().destinations()) {
        var end = stops.get(destination.code());
        if (end == null || end.id().equals(stop.id())) continue;
        for (String line : stop.lines())
          if (end.lines().contains(line)) trains.merge(line, 1, Integer::sum);
      }
    int most = trains.values().stream().mapToInt(Integer::intValue).max().orElse(0);
    var lines = trains.keySet().stream().filter(line -> trains.get(line) == most).toList();
    return lines.size() == 1 ? stop.on(lines.getFirst()) : null;
  }

  private Destination destination(String code) {
    Stop stop = stops.get(code);
    return new Destination(code, stop == null ? null : stop.id());
  }

  private void store(String code, Stop stop, String day, Source source, Object value) {
    var data = new StationData();
    data.code = code;
    data.operatorId = operator;
    data.stationId = stop.id();
    data.serviceDay = day;
    data.revision =
        source.updated() + "/" + source.issued() + "/" + stop.id() + "/" + stop.line() + "/" + day;
    if (value instanceof Timetable) data.revision += "/" + TIMETABLE_FORMAT;
    data.payload = mapper.writeValueAsString(value);
    save.accept(data);
  }

  private static String text(JsonNode node, String key) {
    var value = node.path(key);
    require(value.isString() && !value.asString().isBlank());
    return value.asString();
  }

  private static int integer(JsonNode node, String key) {
    var value = node.path(key);
    require(value.isIntegralNumber() && value.canConvertToInt());
    return value.asInt();
  }

  private static List<String> strings(JsonNode row, String key) {
    if (!row.hasNonNull(key)) return List.of();
    var values = row.path(key);
    require(values.isArray());
    var list = new ArrayList<String>();
    for (var value : values) {
      require(value.isString() && !value.asString().isBlank());
      list.add(value.asString());
    }
    return List.copyOf(list);
  }

  private static void require(boolean valid) {
    if (!valid) throw new IllegalArgumentException("Invalid or incomplete station file");
  }
}
