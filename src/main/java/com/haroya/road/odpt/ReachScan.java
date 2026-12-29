package com.haroya.road.odpt;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

final class ReachScan {
  private static final int LIMIT = ReachGraph.LIMIT;
  private static final int NEVER = Integer.MAX_VALUE;
  private static final int ROUNDS = 5;

  enum Light {
    NIGHT,
    DUSK,
    DAY;

    @com.fasterxml.jackson.annotation.JsonValue
    String code() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  record Closure(String reason, @Nullable String kind, @Nullable Boolean localEnded) {
    Closure(String reason) {
      this(reason, null, null);
    }
  }

  record Place(
      Light light,
      @Nullable Integer arrival,
      int changes,
      @Nullable Integer last,
      @Nullable Integer paired,
      @Nullable Integer spare,
      @Nullable Closure closure,
      @Nullable Integer outbound,
      @Nullable Integer roundTrip,
      @Nullable Integer usualChanges,
      @Nullable Integer usualLast) {}

  record Track(
      Light light,
      @Nullable Integer arrival,
      @Nullable Integer outbound,
      @Nullable Integer roundTrip,
      @Nullable Integer usualLast) {}

  record Result(
      int next, Set<String> lines, Map<String, Place> stations, Map<String, Track> tracks) {}

  record Usual(int[] changes, int[] last) {}

  private static final class Best {
    Light light = Light.NIGHT;
    int arrival = NEVER;
    int changes;
    int train = -1;
    int last = -1;
    int spare = -1;
    int paired = -1;
    int pairedTrain = -1;
  }

  private static final class Stretch {
    int start = NEVER;
    Light light = Light.NIGHT;
    int arrival = NEVER;
    int outbound = -1;
    int roundTrip = -1;
    int usualLast = -1;
  }

  private final ReachGraph graph;
  private final int origin;
  private final int home;
  private final int time;
  private final int dwell;
  private final int access;
  private final int nodes;
  private final int[] latest;
  private final int[] turn;
  private final int[] outbound;
  private final int[] roundTrip;
  private final int[] pathOut;
  private final int[] pathBack;
  private final int[] lastNode;
  private final int[] lastTime;
  private final int[] ready;
  private final int[] arrival;
  private final int[] changes;
  private final int[] boardings;
  private final int[] carrier;
  private final Light[] pathLight;
  private final int[] pathArrival;
  private final int[] passedFrom;
  private final int[] passedBy;
  private final @Nullable Usual usual;
  private int next = LIMIT;

  private ReachScan(
      ReachGraph graph,
      int origin,
      int home,
      int time,
      int dwell,
      int access,
      @Nullable Usual usual) {
    this.graph = graph;
    this.usual = usual;
    this.origin = origin;
    this.home = home;
    this.time = time;
    this.dwell = dwell;
    this.access = access;
    nodes = graph.nodes.length;
    latest = filled(nodes, -1);
    turn = filled(nodes, -1);
    outbound = filled(nodes, -1);
    roundTrip = filled(nodes, -1);
    pathOut = filled(graph.paths.length, -1);
    pathBack = filled(graph.paths.length, -1);
    lastNode = filled(nodes, -1);
    lastTime = filled(nodes, -1);
    ready = filled(nodes, NEVER);
    arrival = filled(nodes, NEVER);
    changes = new int[nodes];
    boardings = new int[nodes];
    carrier = filled(nodes, -1);
    pathLight = new Light[graph.paths.length];
    Arrays.fill(pathLight, Light.NIGHT);
    pathArrival = filled(graph.paths.length, NEVER);
    passedFrom = filled(graph.stations.size(), -1);
    passedBy = filled(graph.stations.size(), -1);
  }

  private static int[] filled(int size, int value) {
    int[] array = new int[size];
    Arrays.fill(array, value);
    return array;
  }

  static Result of(ReachGraph graph, String origin, String home, int time, int dwell, int access) {
    return of(graph, origin, home, time, dwell, access, usual(graph, origin));
  }

  static @Nullable Usual usual(ReachGraph graph, String origin) {
    Integer from = graph.stationIndex.get(origin);
    if (from == null || !graph.served[graph.platforms[from][0]]) return null;
    return new ReachScan(graph, from, from, 0, 0, 0, null).usual();
  }

  static Result of(
      ReachGraph graph,
      String origin,
      String home,
      int time,
      int dwell,
      int access,
      @Nullable Usual usual) {
    var empty = new Result(LIMIT, Set.of(), Map.of(), Map.of());
    Integer from = graph.stationIndex.get(origin);
    if (from == null) return empty;
    int start = graph.platforms[from][0];
    if (!graph.served[start]) return empty;
    var lines = graph.lines(start);
    Integer back = graph.stationIndex.get(home);
    if (back == null || graph.component[graph.platforms[back][0]] != graph.component[start])
      return new Result(LIMIT, lines, Map.of(), Map.of());
    var scan = new ReachScan(graph, from, back, time, dwell, access, usual);
    scan.back();
    scan.profile();
    scan.ride();
    return new Result(scan.next, lines, scan.places(), scan.tracks());
  }

  private int[] near(int node) {
    return graph.platforms[graph.nodes[node].station()];
  }

  private int station(int node) {
    return graph.nodes[node].station();
  }

  private boolean covered(int node) {
    return graph.component[node] == graph.component[graph.platforms[origin][0]];
  }

  private void back() {
    int[] until = filled(nodes, -1);
    var aboard = new boolean[graph.kinds.length];
    for (int node : graph.platforms[home]) until[node] = LIMIT - 1;
    for (int leg = graph.size() - 1; leg >= 0; leg--) {
      if (graph.arrive[leg] >= LIMIT) continue;
      var path = graph.paths[graph.path[leg]];
      int train = graph.train[leg];
      if (!aboard[train] && !(graph.exit(leg) && graph.arrive[leg] <= until[path.b()])) continue;
      aboard[train] = true;
      int depart = graph.depart[leg];
      if (!graph.board(leg) || depart <= latest[path.a()]) continue;
      latest[path.a()] = depart;
      for (int node : near(path.a()))
        until[node] = Math.max(until[node], depart - graph.walk(path.a(), node));
    }
    for (int node = 0; node < nodes; node++) {
      if (station(node) == home) turn[node] = LIMIT - 1;
      else
        for (int other : near(node))
          if (latest[other] >= 0)
            turn[node] = Math.max(turn[node], latest[other] - graph.walk(node, other) - dwell);
    }
  }

  private void profile() {
    int[] started = filled(graph.kinds.length, -1);
    int[] boardedAt = filled(graph.kinds.length, -1);
    int[] boardedTime = filled(graph.kinds.length, -1);
    int[] waiting = filled(nodes, -1);
    int[] pending = filled(graph.size(), -1);
    for (int leg = 0; leg < graph.size(); leg++) {
      var path = graph.paths[graph.path[leg]];
      if (graph.arrive[leg] >= LIMIT || !covered(path.a())) continue;
      int train = graph.train[leg];
      if (graph.board(leg)) {
        waiting[path.a()] = Math.max(waiting[path.a()], pending[leg]);
        int start = station(path.a()) == origin ? graph.depart[leg] : waiting[path.a()];
        if (start > started[train]) {
          started[train] = start;
          boardedAt[train] = path.a();
          boardedTime[train] = graph.depart[leg];
        }
      }
      int start = started[train];
      if (!graph.exit(leg) || start < 0) continue;
      int to = path.b();
      pathOut[graph.path[leg]] = Math.max(pathOut[graph.path[leg]], start);
      if (start > outbound[to]) {
        outbound[to] = start;
        lastNode[to] = boardedAt[train];
        lastTime[to] = boardedTime[train];
      }
      if (graph.arrive[leg] <= turn[to]) {
        roundTrip[to] = Math.max(roundTrip[to], start);
        pathBack[graph.path[leg]] = Math.max(pathBack[graph.path[leg]], start);
      }
      for (int node : near(to)) {
        if (start <= waiting[node]) continue;
        int following = graph.nextBoarding(node, graph.arrive[leg] + graph.walk(to, node));
        if (following >= 0) pending[following] = Math.max(pending[following], start);
      }
    }
  }

  private Usual usual() {
    int[] changes = filled(graph.stations.size(), -1);
    int[] latest = filled(graph.stations.size(), -1);
    int[][] last = new int[ROUNDS][];
    int[][] hours = new int[ROUNDS][graph.stations.size()];
    int[] pending = filled(graph.size(), -1);
    for (int round = 0; round < ROUNDS; round++) {
      last[round] = filled(graph.stations.size(), -1);
      int[] following = round + 1 < ROUNDS ? filled(graph.size(), -1) : null;
      within(pending, following, last[round], hours[round]);
      if (following != null) pending = following;
    }
    for (int station = 0; station < graph.stations.size(); station++) {
      int all = Integer.bitCount(hours[ROUNDS - 1][station]);
      if (all == 0 || station == origin) continue;
      int round = 0;
      while (Integer.bitCount(hours[round][station]) * 2 < all) round++;
      changes[station] = round;
      latest[station] = last[round][station];
    }
    return new Usual(changes, latest);
  }

  private void within(int[] pending, int @Nullable [] following, int[] last, int[] hours) {
    int[] started = filled(graph.kinds.length, -1);
    int[] waiting = filled(nodes, -1);
    for (int leg = 0; leg < graph.size(); leg++) {
      var path = graph.paths[graph.path[leg]];
      if (graph.arrive[leg] >= LIMIT || !covered(path.a())) continue;
      int train = graph.train[leg];
      if (graph.board(leg)) {
        waiting[path.a()] = Math.max(waiting[path.a()], pending[leg]);
        int start = station(path.a()) == origin ? graph.depart[leg] : waiting[path.a()];
        started[train] = Math.max(started[train], start);
      }
      int start = started[train];
      if (!graph.exit(leg) || start < 0) continue;
      int station = station(path.b());
      last[station] = Math.max(last[station], start);
      hours[station] |= 1 << (start / 3600);
      if (following == null) continue;
      for (int node : near(path.b())) {
        int next = graph.nextBoarding(node, graph.arrive[leg] + graph.walk(path.b(), node));
        if (next >= 0) following[next] = Math.max(following[next], start);
      }
    }
  }

  private void ride() {
    int[] aboard = filled(graph.kinds.length, -1);
    for (int node : graph.platforms[origin]) {
      ready[node] = time + access + 1;
      arrival[node] = time;
    }
    for (int leg = 0; leg < graph.size(); leg++) {
      int depart = graph.depart[leg];
      if (depart <= time || graph.arrive[leg] >= LIMIT) continue;
      var path = graph.paths[graph.path[leg]];
      if (!covered(path.a())) continue;
      int train = graph.train[leg];
      if (graph.board(leg)) {
        if (station(path.a()) == origin && depart > time + access)
          next = Math.min(next, depart - access);
        if (aboard[train] < 0 && ready[path.a()] <= depart) aboard[train] = boardings[path.a()];
      }
      if (aboard[train] < 0) continue;
      for (int station : path.skipped()) {
        if (passedFrom[station] >= 0) continue;
        passedFrom[station] = path.a();
        passedBy[station] = train;
      }
      if (graph.exit(leg)) alight(leg, path.b(), aboard[train]);
    }
  }

  private void alight(int leg, int to, int changed) {
    int at = graph.arrive[leg];
    int path = graph.path[leg];
    var light = at <= turn[to] ? Light.DAY : Light.DUSK;
    if (light.compareTo(pathLight[path]) > 0) pathLight[path] = light;
    pathArrival[path] = Math.min(pathArrival[path], at);
    if (at >= arrival[to]) return;
    arrival[to] = at;
    changes[to] = changed;
    carrier[to] = graph.train[leg];
    for (int node : near(to)) {
      int walk = graph.walk(to, node);
      if (at + walk >= ready[node]) continue;
      ready[node] = at + walk;
      boardings[node] = changed + 1;
    }
  }

  private Map<String, Place> places() {
    var found = new Best[graph.stations.size()];
    for (int node = 0; node < nodes; node++) {
      if (!covered(node)) continue;
      int station = station(node);
      if (found[station] == null) found[station] = new Best();
      add(found[station], node, station);
    }
    var ended = localEnds(found);
    var places = new LinkedHashMap<String, Place>();
    for (int station = 0; station < found.length; station++) {
      var best = found[station];
      if (best == null) continue;
      int out = -1;
      int both = -1;
      if (station != origin)
        for (int node : graph.platforms[station]) {
          out = Math.max(out, outbound[node]);
          both = Math.max(both, roundTrip[node]);
        }
      places.put(
          graph.stations.get(station),
          new Place(
              best.light,
              best.arrival == NEVER ? null : best.arrival,
              best.changes,
              known(best.last),
              best.last >= 0 && best.pairedTrain != best.train ? best.paired : null,
              known(best.spare),
              best.light == Light.NIGHT ? closure(station, out, ended) : null,
              known(out),
              known(both),
              usual == null ? null : known(usual.changes()[station]),
              usual == null ? null : known(usual.last()[station])));
    }
    return places;
  }

  private void add(Best best, int node, int station) {
    var light = Light.NIGHT;
    int last = -1;
    int spare = -1;
    int at = arrival[node];
    if (at != NEVER) {
      light = at <= turn[node] && (station != origin || station == home) ? Light.DAY : Light.DUSK;
      if (station != home)
        for (int other : near(node)) {
          int rest = station == origin ? access + 1 : dwell + graph.walk(node, other);
          int margin = latest[other] - at - rest;
          if (margin < 0 || latest[other] <= last) continue;
          last = latest[other];
          spare = margin;
          light = Light.DAY;
        }
    }
    if (at < best.arrival) {
      best.arrival = at;
      best.changes = changes[node];
      best.train = carrier[node];
    }
    if (light.compareTo(best.light) > 0) best.light = light;
    if (last > best.last || (last >= 0 && last == best.last && carrier[node] == best.train)) {
      best.last = last;
      best.spare = spare;
      best.paired = at;
      best.pairedTrain = carrier[node];
    }
  }

  private Closure closure(int station, int out, Map<Integer, Integer> ended) {
    if (passedFrom[station] >= 0) {
      int local = ended.getOrDefault(station, -1);
      return new Closure("passed", graph.kinds[passedBy[station]], local >= 0 && local <= time);
    }
    if (out < 0) return new Closure("noConnection");
    if (out > time && out <= time + access) return new Closure("missedAccess");
    for (int node : graph.platforms[station]) {
      if (outbound[node] != out) continue;
      int change = lastNode[node];
      if (change >= 0
          && station(change) != origin
          && ready[change] != NEVER
          && ready[change] > lastTime[node]) return new Closure("missedTransfer");
      break;
    }
    return new Closure("departed");
  }

  private Map<Integer, Integer> localEnds(@Nullable Best[] found) {
    var wanted = new HashMap<Integer, Set<Integer>>();
    for (int station = 0; station < found.length; station++)
      if (found[station] != null && found[station].light == Light.NIGHT && passedFrom[station] >= 0)
        wanted.computeIfAbsent(passedFrom[station], k -> new HashSet<>()).add(station);
    var ends = new HashMap<Integer, Integer>();
    if (wanted.isEmpty()) return ends;
    var boarded = new HashMap<Integer, Map<Integer, Integer>>();
    for (int leg = 0; leg < graph.size(); leg++) {
      int train = graph.train[leg];
      if (!graph.local(train)) continue;
      var path = graph.paths[graph.path[leg]];
      if (graph.board(leg) && wanted.containsKey(path.a()))
        boarded.computeIfAbsent(train, k -> new HashMap<>()).put(path.a(), graph.depart[leg]);
      if (!graph.exit(leg) || !boarded.containsKey(train)) continue;
      int to = station(path.b());
      boarded
          .get(train)
          .forEach(
              (from, depart) -> {
                if (wanted.get(from).contains(to)) ends.merge(to, depart, Math::max);
              });
    }
    return ends;
  }

  private Map<String, Track> tracks() {
    var found = new LinkedHashMap<String, Stretch>();
    for (int i = 0; i < graph.paths.length; i++) {
      var path = graph.paths[i];
      if (!covered(path.a())) continue;
      int start = Math.min(arrival[path.a()], LIMIT);
      boolean ridden = pathArrival[i] != NEVER;
      int both = Math.min(pathOut[i], Math.min(usualLast(path.a()), usualLast(path.b())));
      for (String hop : path.hops()) {
        var stretch = found.computeIfAbsent(hop, k -> new Stretch());
        stretch.outbound = Math.max(stretch.outbound, pathOut[i]);
        stretch.roundTrip = Math.max(stretch.roundTrip, pathBack[i]);
        stretch.usualLast = Math.max(stretch.usualLast, both);
        if (start > stretch.start && stretch.arrival != NEVER) continue;
        if (start < stretch.start && ridden) {
          stretch.light = Light.NIGHT;
          stretch.arrival = NEVER;
        }
        if (ridden) stretch.start = Math.min(stretch.start, start);
        if (pathLight[i].compareTo(stretch.light) > 0) stretch.light = pathLight[i];
        stretch.arrival = Math.min(stretch.arrival, pathArrival[i]);
      }
    }
    var tracks = new LinkedHashMap<String, Track>();
    found.forEach(
        (hop, stretch) ->
            tracks.put(
                hop,
                new Track(
                    stretch.light,
                    stretch.arrival == NEVER ? null : stretch.arrival,
                    known(stretch.outbound),
                    known(stretch.roundTrip),
                    known(stretch.usualLast))));
    return tracks;
  }

  private int usualLast(int node) {
    if (station(node) == origin) return LIMIT;
    return usual == null ? -1 : usual.last()[station(node)];
  }

  private static @Nullable Integer known(int value) {
    return value < 0 ? null : value;
  }
}
