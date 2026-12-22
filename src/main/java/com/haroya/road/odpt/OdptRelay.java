package com.haroya.road.odpt;

import static com.haroya.road.odpt.OdptError.UNAVAILABLE;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.haroya.road.common.ApiException;
import com.haroya.road.odpt.FeedStore.Saved;
import com.haroya.road.odpt.OdptTokens.Feed;
import com.haroya.road.odpt.Operator.FeedType;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

final class OdptRelay {
  private final FeedPolicy policy;
  private final Clock clock;
  private final OdptClient client;
  private final FeedStore store;
  private final OdptTokens tokens;
  private final List<Operator> operators;
  private final StationIndex stations;
  private final FeedCache<Feed, StationIndex.Links> links;
  private final FeedCache<Feed, List<Notice>> notices;
  private final FeedCache<Feed, TrainBoard.Batch> trains;
  private final FeedCache<Trip, List<Fare>> fares;

  OdptRelay(
      Clock clock,
      OdptClient client,
      FeedStore store,
      OdptTokens tokens,
      List<Operator> operators,
      FeedPolicy policy)
      throws IOException {
    this.policy = policy;
    this.clock = clock;
    this.client = client;
    this.store = store;
    this.tokens = tokens;
    this.operators = operators;
    stations = new StationIndex(operators);
    int capacity = policy.once() ? 0 : operators.size();
    links = new FeedCache<>(clock, capacity);
    notices = new FeedCache<>(clock, capacity);
    trains = new FeedCache<>(clock, capacity);
    fares = new FeedCache<>(clock, policy.once() ? 0 : 512);
  }

  record Notice(
      String operator,
      String line,
      String text,
      String status,
      @JsonProperty("dc:date") Instant date) {}

  record Fare(
      String operator, String owner, int ic, int ticket, @JsonProperty("dc:date") Instant date) {}

  record Result<T>(
      String source, boolean complete, @JsonProperty("dc:date") Instant date, List<T> items) {}

  private record Trip(Feed feed, String from, String to) {}

  TrainBoard trains() {
    var batches = fetch(FeedType.TRAINS, op -> true, this::trains);
    return TrainBoard.combine(
        source(batches.data().keySet()),
        List.copyOf(batches.data().values()),
        clock.instant(),
        policy.once());
  }

  private TrainBoard.Batch trains(Feed feed) {
    return trains.get(
        feed,
        () -> stored(feed, FeedType.TRAINS, "", new TypeReference<>() {}, () -> loadTrains(feed)));
  }

  private Saved<TrainBoard.Batch> loadTrains(Feed feed) {
    var index = links(feed);
    return feed.request(
        FeedType.TRAINS,
        () ->
            TrainBoard.parse(feed.operator(), index, client.rows(feed, "Train"), clock.instant()));
  }

  Result<Notice> notices() {
    var batches = fetch(FeedType.NOTICES, op -> true, this::notices);
    return result(batches, Notice::date);
  }

  private List<Notice> notices(Feed feed) {
    return notices.get(
        feed,
        () ->
            stored(feed, FeedType.NOTICES, "", new TypeReference<>() {}, () -> loadNotices(feed)));
  }

  private Saved<List<Notice>> loadNotices(Feed feed) {
    var index = links(feed);
    return feed.request(
        FeedType.NOTICES, () -> parseNotices(feed, index, client.rows(feed, "TrainInformation")));
  }

  private Saved<List<Notice>> parseNotices(
      Feed feed, StationIndex.Links index, List<JsonNode> rows) {
    var items = new ArrayList<Notice>();
    Instant now = clock.instant();
    Instant until = Instant.MAX;
    for (var row : rows) {
      Instant valid = instant(row, "dc:valid");
      if (valid != null && valid.isBefore(until)) until = valid;
      int frequency = row.path("odpt:frequency").asInt(0);
      if (frequency > 0 && now.plusSeconds(frequency).isBefore(until))
        until = now.plusSeconds(frequency);
      String text = row.at("/odpt:trainInformationText/ja").asString("");
      if (text.isBlank()) continue;
      for (var line : index.lines(row.path("odpt:railway").asString(""))) {
        items.add(
            new Notice(
                feed.operator().id(),
                line.id(),
                text,
                row.at("/odpt:trainInformationStatus/ja").asString(null),
                instant(row, "dc:date")));
      }
    }
    if (!until.isAfter(now)) throw UNAVAILABLE.exception();
    Instant minimum = now.plusSeconds(60);
    if (until.equals(Instant.MAX) || until.isBefore(minimum)) until = minimum;
    return new Saved<>(List.copyOf(items), until, until);
  }

  Result<Fare> fares(String from, String to) {
    var batches =
        fetch(
            FeedType.FARES,
            op -> !from.equals(to) && stations.serves(op, from) && stations.serves(op, to),
            feed -> fare(new Trip(feed, from, to)));
    return result(batches, Fare::date);
  }

  private List<Fare> fare(Trip trip) {
    String pair = trip.from() + ":" + trip.to();
    return fares.get(
        trip,
        () ->
            stored(
                trip.feed(), FeedType.FARES, pair, new TypeReference<>() {}, () -> loadFare(trip)));
  }

  private Saved<List<Fare>> loadFare(Trip trip) {
    var index = links(trip.feed());
    var result = trip.feed().request(FeedType.FARES, () -> findFare(trip, index));
    Instant now = clock.instant();
    if (!result.isEmpty()) return lasting(result, now, 30);
    Instant until = now.plus(Duration.ofDays(1));
    return new Saved<>(result, until, until);
  }

  private List<Fare> findFare(Trip trip, StationIndex.Links index) {
    var op = trip.feed().operator();
    var origins = index.codes(trip.from());
    var destinations = index.codes(trip.to());
    if (origins.isEmpty() || destinations.isEmpty()) return List.of();
    var combined =
        policy.once()
            ? client.fares(trip.feed(), String.join(",", origins), String.join(",", destinations))
            : null;
    for (String from : origins) {
      for (String to : destinations) {
        var rows = combined != null ? combined : client.fares(trip.feed(), from, to);
        for (var row : rows) {
          if (!from.equals(row.path("odpt:fromStation").asString(""))
              || !to.equals(row.path("odpt:toStation").asString(""))) continue;
          int ic = row.path("odpt:icCardFare").asInt(-1);
          int ticket = row.path("odpt:ticketFare").asInt(-1);
          if (ic > 0 && ticket >= 0)
            return List.of(new Fare(op.id(), op.owner(), ic, ticket, instant(row, "dc:date")));
        }
      }
    }
    return List.of();
  }

  private StationIndex.Links links(Feed feed) {
    return links.get(
        feed,
        () -> stored(feed, FeedType.RAILWAYS, "", new TypeReference<>() {}, () -> loadLinks(feed)));
  }

  private Saved<StationIndex.Links> loadLinks(Feed feed) {
    var result =
        feed.request(
            FeedType.RAILWAYS, () -> stations.link(feed.operator(), client.rows(feed, "Railway")));
    return lasting(result, clock.instant(), 7);
  }

  private static <T> Saved<T> lasting(T value, Instant now, int days) {
    return new Saved<>(value, now.plus(Duration.ofDays(days)), now.plus(Duration.ofDays(90)));
  }

  private <T> FeedCache.Entry<T> stored(
      Feed feed, FeedType kind, String pair, TypeReference<T> type, Supplier<Saved<T>> refresh) {
    if (kind == FeedType.TRAINS && !policy.once()) {
      var batch = refresh.get();
      return new FeedCache.Entry<>(batch.value(), batch.freshUntil());
    }
    var op = feed.operator();
    var key = new StoredFeed.Key(op.id(), op.challenge(), kind.name(), pair);
    var saved = policy.once() || feed.canReuse() ? store.read(key, type) : null;
    if (saved != null && (policy.once() || clock.instant().isBefore(saved.freshUntil()))) {
      return new FeedCache.Entry<>(saved.value(), saved.freshUntil());
    }
    Saved<T> next;
    try {
      next = refresh.get();
    } catch (ApiException failure) {
      if (saved == null || !feed.canReuse() || !clock.instant().isBefore(saved.discardAt()))
        throw failure;
      Instant retry = feed.retryAt(kind);
      return new FeedCache.Entry<>(
          saved.value(), retry.isBefore(saved.discardAt()) ? retry : saved.discardAt());
    }
    if (policy.allows(op, clock.instant())) store.save(key, next);
    return new FeedCache.Entry<>(next.value(), next.freshUntil());
  }

  private record Batches<T>(Map<Feed, T> data, boolean complete) {}

  private <T> Batches<T> fetch(
      FeedType type, Predicate<Operator> requested, Function<Feed, T> get) {
    Instant now = clock.instant();
    var candidates =
        tokens.feeds(operators, clock, policy).stream()
            .filter(feed -> policy.allows(feed.operator(), now))
            .filter(feed -> feed.operator().feeds().contains(type))
            .toList();
    if (candidates.stream().noneMatch(Feed::available)) throw UNAVAILABLE.exception();
    var selected = candidates.stream().filter(feed -> requested.test(feed.operator())).toList();
    var active = selected.stream().filter(Feed::available).toList();
    if (!selected.isEmpty() && active.isEmpty()) throw UNAVAILABLE.exception();
    if (active.isEmpty()) return new Batches<>(Map.of(), true);
    var results = new LinkedHashMap<Feed, T>();
    if (active.size() == 1) {
      var feed = active.getFirst();
      results.put(feed, get.apply(feed));
    } else {
      fetchParallel(type, active, get, results);
    }
    Instant finished = clock.instant();
    results.keySet().removeIf(feed -> !policy.allows(feed.operator(), finished));
    if (results.isEmpty()) throw UNAVAILABLE.exception();
    boolean complete =
        type != FeedType.NOTICES
            || selected.stream()
                .filter(feed -> !feed.token().isBlank() && policy.allows(feed.operator(), finished))
                .allMatch(results::containsKey);
    return new Batches<>(Collections.unmodifiableMap(results), complete);
  }

  private static <T> void fetchParallel(
      FeedType type, List<Feed> active, Function<Feed, T> get, Map<Feed, T> results) {
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      var calls = new LinkedHashMap<Feed, CompletableFuture<T>>();
      for (var feed : active) {
        calls.put(feed, CompletableFuture.supplyAsync(() -> get.apply(feed), workers));
      }
      for (var call : calls.entrySet()) {
        var feed = call.getKey();
        try {
          results.put(feed, call.getValue().join());
        } catch (CompletionException e) {
          if (!(e.getCause() instanceof ApiException)) throw UNAVAILABLE.exception();
          if (type == FeedType.FARES && feed.available()) throw UNAVAILABLE.exception();
        }
      }
    }
  }

  private static String source(Collection<Feed> feeds) {
    String credits =
        feeds.stream().map(f -> f.operator().credit()).collect(Collectors.joining("・"));
    return "公共交通オープンデータセンター（ODPT）・公共交通オープンデータ協議会"
        + (credits.isEmpty() ? "" : "・" + credits)
        + " 提供データを加工";
  }

  private static <T> Result<T> result(Batches<List<T>> response, Function<T, Instant> stamp) {
    var batches = response.data();
    var items = batches.values().stream().flatMap(List::stream).distinct().toList();
    Instant latest =
        items.stream()
            .map(stamp)
            .filter(Objects::nonNull)
            .max(Comparator.naturalOrder())
            .orElse(null);
    return new Result<>(source(batches.keySet()), response.complete(), latest, items);
  }

  static Instant instant(JsonNode row, String name) {
    String value = row.path(name).asString("");
    if (value.isBlank()) return null;
    try {
      return OffsetDateTime.parse(value.replaceFirst("([+-][0-9]{2})([0-9]{2})$", "$1:$2"))
          .toInstant();
    } catch (DateTimeParseException e) {
      throw UNAVAILABLE.exception();
    }
  }
}
