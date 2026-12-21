package com.haroya.road.odpt;

import static com.haroya.road.odpt.OdptError.UNAVAILABLE;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.haroya.road.common.ApiException;
import com.haroya.road.odpt.OdptTokens.Feed;
import com.haroya.road.odpt.Operator.FeedType;
import java.io.IOException;
import java.time.Clock;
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
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;

final class OdptRelay {
  private final Clock clock;
  private final OdptClient client;
  private final OdptTokens tokens;
  private final List<Operator> operators;
  private final StationIndex stations;
  private final FeedCache<Feed, StationIndex.Links> links;
  private final FeedCache<Feed, List<Notice>> notices;
  private final FeedCache<Feed, TrainBoard.Batch> trains;
  private final FeedCache<Trip, List<Fare>> fares;

  OdptRelay(Clock clock, OdptClient client, OdptTokens tokens, List<Operator> operators)
      throws IOException {
    this.clock = clock;
    this.client = client;
    this.tokens = tokens;
    this.operators = operators;
    stations = new StationIndex(operators);
    links = new FeedCache<>(clock, operators.size());
    notices = new FeedCache<>(clock, operators.size());
    trains = new FeedCache<>(clock, operators.size());
    fares = new FeedCache<>(clock, 512);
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
    var batches =
        fetch(FeedType.TRAINS, op -> true, feed -> trains.get(feed, () -> loadTrains(feed)));
    return TrainBoard.combine(source(batches.keySet()), List.copyOf(batches.values()));
  }

  private FeedCache.Entry<TrainBoard.Batch> loadTrains(Feed feed) {
    var index = links(feed);
    var rows = client.rows(feed, "Train");
    return TrainBoard.parse(feed.operator(), index, rows, clock.instant());
  }

  Result<Notice> notices() {
    var batches =
        fetch(FeedType.NOTICES, op -> true, feed -> notices.get(feed, () -> loadNotices(feed)));
    return result(batches, Notice::date);
  }

  private FeedCache.Entry<List<Notice>> loadNotices(Feed feed) {
    var index = links(feed);
    var items = new ArrayList<Notice>();
    for (var row : client.rows(feed, "TrainInformation")) {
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
    return new FeedCache.Entry<>(List.copyOf(items), clock.instant().plusSeconds(60));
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
    return fares.get(
        trip, () -> new FeedCache.Entry<>(loadFare(trip), clock.instant().plusSeconds(86400)));
  }

  private List<Fare> loadFare(Trip trip) {
    var index = links(trip.feed());
    var op = trip.feed().operator();
    for (String from : index.codes(trip.from())) {
      for (String to : index.codes(trip.to())) {
        for (var row : client.fares(trip.feed(), from, to)) {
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
        () ->
            new FeedCache.Entry<>(
                stations.link(feed.operator(), client.rows(feed, "Railway")),
                clock.instant().plusSeconds(86400)));
  }

  private List<Feed> activeFeeds(FeedType type, Predicate<Operator> requested) {
    var candidates =
        tokens.feeds(operators, clock).stream()
            .filter(feed -> feed.operator().feeds().contains(type))
            .toList();
    if (candidates.stream().noneMatch(Feed::available)) throw UNAVAILABLE.exception();
    var selected = candidates.stream().filter(feed -> requested.test(feed.operator())).toList();
    var active = selected.stream().filter(Feed::available).toList();
    if (!selected.isEmpty() && active.isEmpty()) throw UNAVAILABLE.exception();
    return active;
  }

  private <T> Map<Feed, T> fetch(
      FeedType type, Predicate<Operator> requested, Function<Feed, T> get) {
    var active = activeFeeds(type, requested);
    if (active.isEmpty()) return Map.of();
    if (active.size() == 1) {
      var feed = active.getFirst();
      return Map.of(feed, get.apply(feed));
    }

    var results = new LinkedHashMap<Feed, T>();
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
          if (type != FeedType.TRAINS && feed.available()) throw UNAVAILABLE.exception();
        }
      }
    }
    if (results.isEmpty()) throw UNAVAILABLE.exception();
    return Collections.unmodifiableMap(results);
  }

  private static String source(Collection<Feed> feeds) {
    String credits =
        feeds.stream().map(f -> f.operator().credit()).collect(Collectors.joining("・"));
    return "公共交通オープンデータセンター（ODPT）・公共交通オープンデータ協議会"
        + (credits.isEmpty() ? "" : "・" + credits)
        + " 提供データを加工";
  }

  private static <T> Result<T> result(Map<Feed, List<T>> batches, Function<T, Instant> stamp) {
    var items = batches.values().stream().flatMap(List::stream).distinct().toList();
    Instant latest =
        items.stream()
            .map(stamp)
            .filter(Objects::nonNull)
            .max(Comparator.naturalOrder())
            .orElse(null);
    return new Result<>(source(batches.keySet()), true, latest, items);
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
