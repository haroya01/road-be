package com.haroya.road.odpt;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

final class ReachFile {
  private final String day;
  private final ReachGraph.Builder graph;
  private final Set<String> services = new HashSet<>();
  private final List<Integer> nodes = new ArrayList<>();
  private final List<String[]> paths = new ArrayList<>();
  private final Map<String, String> kinds = new HashMap<>();
  private int trains;
  private final Map<String, Integer> used = new HashMap<>();
  private final List<ReachNetwork.Source> sources = new ArrayList<>();

  private ReachFile(LocalDate day, ReachGraph.Builder graph) {
    this.day = day.toString();
    this.graph = graph;
  }

  static List<ReachNetwork.Source> read(Path file, LocalDate day, ReachGraph.Builder graph)
      throws IOException {
    var reader = new ReachFile(day, graph);
    try (var rows =
        new BufferedReader(
            new InputStreamReader(
                new GZIPInputStream(Files.newInputStream(file), 1 << 16),
                StandardCharsets.UTF_8))) {
      for (String row = rows.readLine(); row != null; row = rows.readLine())
        reader.add(row.split("\t", -1));
    }
    return reader.sources;
  }

  private void add(String[] row) {
    switch (row[0]) {
      case "source" ->
          sources.add(new ReachNetwork.Source(row[1], row[2], row[3], null, new HashSet<>()));
      case "line" -> sources.get(Integer.parseInt(row[2])).lines().add(row[1]);
      case "day" -> {
        if (row[1].equals(day)) services.add(row[2]);
      }
      case "node" -> nodes.add(graph.node(row[1], row[2], row[3]));
      case "path" -> paths.add(row);
      case "kind" -> kinds.put(row[1], row[2]);
      case "leg" -> {
        if (services.contains(row[5])) leg(row);
      }
      default -> throw new IllegalArgumentException("unknown reach row");
    }
  }

  private void leg(String[] row) {
    int train = Integer.parseInt(row[3]);
    while (trains <= train) graph.train(kinds.get(String.valueOf(trains++)));
    int path = used.computeIfAbsent(row[4], id -> path(paths.get(Integer.parseInt(id))));
    graph.leg(
        train,
        Integer.parseInt(row[1]),
        Integer.parseInt(row[2]),
        path,
        row[6].equals("1"),
        row[7].equals("1"));
  }

  private int path(String[] row) {
    var hops = row[3].isEmpty() ? List.<String>of() : List.of(row[3].split(","));
    return graph.path(
        nodes.get(Integer.parseInt(row[1])), nodes.get(Integer.parseInt(row[2])), hops);
  }
}
