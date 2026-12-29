package com.haroya.road.odpt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

final class ReachGraph {
  static final int LIMIT = 97200;
  private static final byte BOARD = 1;
  private static final byte EXIT = 2;
  private static final int INDEX_BITS = 22;
  private static final int TRAIN_BITS = 20;

  record Node(int station, String line) {}

  record Path(int a, int b, List<String> hops, int[] skipped) {}

  final List<String> stations;
  final Map<String, Integer> stationIndex;
  final Node[] nodes;
  final int[][] platforms;
  final Path[] paths;
  final int[] component;
  final boolean[] served;
  final @Nullable String[] kinds;
  final int[] depart;
  final int[] arrive;
  final int[] train;
  final int[] path;
  private final int[] place;
  private final int[][] walks;
  private final byte[] calls;
  private final int[] boardings;
  private final int[] boardingStart;

  private ReachGraph(Builder from) {
    stations = List.copyOf(from.stations.keySet());
    stationIndex = Map.copyOf(from.stations);
    nodes = from.nodes.toArray(Node[]::new);
    paths = from.paths.toArray(Path[]::new);
    kinds = from.kinds.toArray(String[]::new);
    var stops = new ArrayList<List<Integer>>();
    for (int i = 0; i < stations.size(); i++) stops.add(new ArrayList<>());
    for (int i = 0; i < nodes.length; i++) stops.get(nodes[i].station()).add(i);
    platforms =
        stops.stream()
            .map(list -> list.stream().mapToInt(Integer::intValue).toArray())
            .toArray(int[][]::new);
    place = new int[nodes.length];
    walks = new int[nodes.length][];
    for (var platform : platforms) {
      for (int i = 0; i < platform.length; i++) {
        var node = nodes[platform[i]];
        place[platform[i]] = i;
        walks[platform[i]] =
            Arrays.stream(platform)
                .map(
                    other ->
                        TransferTimes.seconds(
                            stations.get(node.station()), node.line(), nodes[other].line()))
                .toArray();
      }
    }
    int count = from.count;
    long[] order = new long[count];
    for (int i = 0; i < count; i++)
      order[i] =
          ((long) from.depart[i] << (TRAIN_BITS + INDEX_BITS))
              | ((long) from.train[i] << INDEX_BITS)
              | i;
    Arrays.sort(order);
    depart = new int[count];
    arrive = new int[count];
    train = new int[count];
    path = new int[count];
    calls = new byte[count];
    boardingStart = new int[nodes.length + 1];
    for (int i = 0; i < count; i++) {
      int source = (int) (order[i] & (1 << INDEX_BITS) - 1);
      depart[i] = from.depart[source];
      arrive[i] = from.arrive[source];
      train[i] = from.train[source];
      path[i] = from.path[source];
      calls[i] = from.calls[source];
      if (board(i)) boardingStart[paths[path[i]].a() + 1]++;
    }
    for (int i = 0; i < nodes.length; i++) boardingStart[i + 1] += boardingStart[i];
    boardings = new int[boardingStart[nodes.length]];
    int[] next = boardingStart.clone();
    for (int i = 0; i < count; i++) if (board(i)) boardings[next[paths[path[i]].a()]++] = i;
    component = new int[nodes.length];
    served = new boolean[nodes.length];
    connect();
  }

  private void connect() {
    for (int i = 0; i < nodes.length; i++) component[i] = platforms[nodes[i].station()][0];
    var used = new boolean[paths.length];
    for (int leg = 0; leg < path.length; leg++) used[path[leg]] = true;
    for (int i = 0; i < paths.length; i++) {
      if (!used[i]) continue;
      int a = root(paths[i].a());
      int b = root(paths[i].b());
      component[Math.max(a, b)] = Math.min(a, b);
      served[Math.min(a, b)] = true;
    }
    for (int i = 0; i < nodes.length; i++) if (served[i]) served[root(i)] = true;
    for (int i = 0; i < nodes.length; i++) component[i] = root(i);
    for (int i = 0; i < nodes.length; i++) served[i] = served[component[i]];
  }

  private int root(int node) {
    while (component[node] != node) node = component[node];
    return node;
  }

  int size() {
    return depart.length;
  }

  boolean board(int leg) {
    return (calls[leg] & BOARD) != 0;
  }

  boolean exit(int leg) {
    return (calls[leg] & EXIT) != 0;
  }

  boolean local(int train) {
    String kind = kinds[train];
    return kind != null && (kind.equals("各停") || kind.endsWith(".Local"));
  }

  int walk(int from, int to) {
    return walks[from][place[to]];
  }

  int nextBoarding(int node, int time) {
    int low = boardingStart[node];
    int high = boardingStart[node + 1];
    int end = high;
    while (low < high) {
      int middle = (low + high) >>> 1;
      if (depart[boardings[middle]] < time) low = middle + 1;
      else high = middle;
    }
    return low < end ? boardings[low] : -1;
  }

  Set<String> lines(int node) {
    var lines = new LinkedHashSet<String>();
    if (served[node])
      for (int i = 0; i < nodes.length; i++)
        if (component[i] == component[node]) lines.add(nodes[i].line());
    return lines;
  }

  static final class Builder {
    private record Stop(String station, String line, String stop) {}

    private record Way(int a, int b, List<String> hops) {}

    private final Map<String, Integer> stations = new LinkedHashMap<>();
    private final Map<Stop, Integer> stops = new HashMap<>();
    private final Map<Way, Integer> ways = new HashMap<>();
    private final List<Node> nodes = new ArrayList<>();
    private final List<Path> paths = new ArrayList<>();
    private final List<@Nullable String> kinds = new ArrayList<>();
    private int count;
    private int[] depart = new int[1024];
    private int[] arrive = new int[1024];
    private int[] train = new int[1024];
    private int[] path = new int[1024];
    private byte[] calls = new byte[1024];

    int node(String station, String line, String stop) {
      return stops.computeIfAbsent(
          new Stop(station, line, stop),
          key -> {
            nodes.add(new Node(stations.computeIfAbsent(station, s -> stations.size()), line));
            return nodes.size() - 1;
          });
    }

    int path(int a, int b, List<String> hops) {
      return ways.computeIfAbsent(
          new Way(a, b, hops),
          key -> {
            paths.add(new Path(a, b, hops, new int[0]));
            return paths.size() - 1;
          });
    }

    int train(@Nullable String kind) {
      kinds.add(kind == null ? null : kind.intern());
      return kinds.size() - 1;
    }

    void leg(int train, int depart, int arrive, int path, boolean board, boolean exit) {
      if (count == this.depart.length) {
        int size = count * 2;
        this.depart = Arrays.copyOf(this.depart, size);
        this.arrive = Arrays.copyOf(this.arrive, size);
        this.train = Arrays.copyOf(this.train, size);
        this.path = Arrays.copyOf(this.path, size);
        calls = Arrays.copyOf(calls, size);
      }
      this.depart[count] = depart;
      this.arrive[count] = arrive;
      this.train[count] = train;
      this.path[count] = path;
      calls[count] = (byte) ((board ? BOARD : 0) | (exit ? EXIT : 0));
      count++;
    }

    ReachGraph build() {
      if (count >= 1 << INDEX_BITS || kinds.size() >= 1 << TRAIN_BITS)
        throw new IllegalStateException("reach graph is too large");
      paths.replaceAll(path -> path.hops().size() > 1 ? passing(path) : path);
      return new ReachGraph(this);
    }

    private Path passing(Path path) {
      int from = nodes.get(path.a()).station();
      int to = nodes.get(path.b()).station();
      int[] skipped =
          path.hops().stream()
              .flatMap(hop -> Arrays.stream(hop.split("\\|", -1)).skip(1))
              .distinct()
              .map(stations::get)
              .filter(station -> station != null && station != from && station != to)
              .mapToInt(Integer::intValue)
              .toArray();
      return new Path(path.a(), path.b(), path.hops(), skipped);
    }
  }
}
