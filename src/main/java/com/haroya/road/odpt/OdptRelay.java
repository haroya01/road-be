package com.haroya.road.odpt;

import static com.haroya.road.odpt.OdptError.UNAVAILABLE;

import com.fasterxml.jackson.annotation.JsonInclude;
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
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.TransactionException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

final class OdptRelay {
  static final int FARES_PER_MINUTE = 30;
  private static final int FARES_PER_DAY = 3000;
  private final FeedPolicy policy;
  private final Clock clock;
  private final OdptClient client;
  private final FeedStore store;
  private final OdptTokens tokens;
  private final List<Operator> operators;
  private final StationIndex stations;
  private final Map<Operator, LineDelays> delays = new ConcurrentHashMap<>();
  private final CallBudget fareBudget;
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
    fareBudget = new CallBudget(clock, FARES_PER_MINUTE, FARES_PER_DAY);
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
      @JsonProperty("dc:date") Instant date,
      String railway,
      String cause,
      String range,
      String stationFrom,
      String stationTo,
      String railDirection,
      Instant timeOfOrigin,
      Instant checkedAt,
      Instant providerValidUntil,
      Instant validUntil) {
    Notice {
      Objects.requireNonNull(operator);
      Objects.requireNonNull(text);
    }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    String scope() {
      return line == null ? "operator" : "line";
    }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    String category() {
      if (status == null || status.isBlank())
        return text.strip().equals("平常運転") ? "normal" : "unknown";
      return switch (status) {
        case "平常運転" -> "normal";
        case "お知らせ" -> "information";
        case "遅延" -> "delay";
        case "運転見合わせ" -> "suspended";
        case "一部運休" -> "partialCancellation";
        default -> "unknown";
      };
    }
  }

  record Fare(
      String operator,
      String owner,
      int ic,
      int ticket,
      @JsonProperty("dc:date") Instant date,
      @Nullable Instant fetchedAt) {}

  record Result<T>(
      String source,
      boolean complete,
      List<String> missing,
      @JsonProperty("dc:date") Instant date,
      List<T> items,
      @JsonInclude(JsonInclude.Include.NON_NULL) Instant nextUpdateAt) {}

  private record Trip(Feed feed, String from, String to) {}

  TrainBoard trains() {
    var batches = fetch(FeedType.TRAINS, op -> true, this::trains);
    return TrainBoard.combine(
        source(batches.data().keySet()),
        List.copyOf(batches.data().values()),
        clock.instant(),
        policy.once(),
        batches.missing());
  }

  Map<Operator, TrainBoard.Batch> batches(Set<String> requested) {
    var found = new LinkedHashMap<Operator, TrainBoard.Batch>();
    fetch(FeedType.TRAINS, op -> requested.contains(op.id()), this::trains)
        .data()
        .forEach((feed, batch) -> found.put(feed.operator(), batch));
    return found;
  }

  private TrainBoard.Batch trains(Feed feed) {
    return trains.get(
        feed,
        () -> {
          try {
            return stored(
                feed, FeedType.TRAINS, "", new TypeReference<>() {}, () -> loadTrains(feed));
          } catch (ApiException failure) {
            delays.remove(feed.operator());
            throw failure;
          }
        });
  }

  private Saved<TrainBoard.Batch> loadTrains(Feed feed) {
    var index = links(feed);
    var saved =
        feed.request(
            FeedType.TRAINS,
            () ->
                TrainBoard.parse(
                    feed.operator(),
                    index,
                    client.rows(feed, "Train"),
                    clock.instant(),
                    accessEnd(feed)));
    var op = feed.operator();
    if (!policy.once() && policy.allows(op, clock.instant())) {
      var estimates = delays.computeIfAbsent(op, k -> new LineDelays()).update(saved.value());
      try {
        if (!estimates.isEmpty()) store.saveDelays(op.challenge(), estimates);
      } catch (DataAccessException | TransactionException unavailable) {
        return saved;
      }
    }
    return saved;
  }

  @Scheduled(fixedDelay = 60, timeUnit = TimeUnit.SECONDS)
  void expireDelays() {
    Instant now = clock.instant();
    delays.values().forEach(monitor -> monitor.expire(now));
  }

  record Line(
      String line,
      String operator,
      List<Notice> official,
      List<LineDelays.Estimate> estimates,
      String reason) {}

  record Status(String source, Instant asOf, List<Line> items) {}

  record History(
      String source,
      String line,
      boolean estimated,
      Instant from,
      Instant asOf,
      int intervalSec,
      List<DelayBucket.Point> items) {}

  Status lineStatus() {
    Instant now = clock.instant();
    var items = new ArrayList<Line>();
    var feeds =
        tokens.feeds(operators, clock, policy).stream()
            .filter(feed -> policy.allows(feed.operator(), now))
            .toList();
    for (var feed : feeds) {
      var op = feed.operator();
      var loaded = notices.peek(feed);
      var official =
          loaded == null
              ? List.<Notice>of()
              : loaded.stream()
                  .filter(n -> n.validUntil() != null && now.isBefore(n.validUntil()))
                  .toList();
      var monitor = delays.get(op);
      var current = monitor == null ? List.<LineDelays.Estimate>of() : monitor.current(now);
      for (String line : op.lines().stream().sorted().toList()) {
        var announcements =
            official.stream().filter(n -> n.line() == null || n.line().equals(line)).toList();
        var observations = current.stream().filter(e -> e.line().equals(line)).toList();
        items.add(
            new Line(
                line,
                op.id(),
                announcements,
                observations,
                observations.isEmpty() ? "noData" : null));
      }
    }
    return new Status(source(feeds), now, List.copyOf(items));
  }

  History history(String line) {
    var op =
        operators.stream()
            .filter(o -> o.lines().contains(line))
            .findFirst()
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "not_found"));
    Instant now = clock.instant();
    Instant from = DelayBucket.start(now).minusSeconds(287 * 300);
    var points =
        policy.allows(op, now) ? store.delays(line, from, now) : List.<DelayBucket.Point>of();
    return new History(
        credit(op.credit()),
        line,
        true,
        from,
        now,
        300,
        policy.allows(op, clock.instant()) ? points : List.of());
  }

  Result<Notice> notices() {
    var batches = fetch(FeedType.NOTICES, op -> true, this::notices);
    Instant now = clock.instant();
    var filtered = new LinkedHashMap<Feed, List<Notice>>();
    Instant nextUpdateAt = null;
    for (var batch : batches.data().entrySet()) {
      var entry = batch.getValue();
      if (!policy.once()) nextUpdateAt = FeedTime.earlier(nextUpdateAt, entry.until());
      var items =
          entry.value().stream()
              .filter(
                  item ->
                      policy.once() || item.validUntil() == null || now.isBefore(item.validUntil()))
              .toList();
      filtered.put(batch.getKey(), items);
    }
    return result(new Batches<>(filtered, batches.missing()), Notice::date, nextUpdateAt);
  }

  private FeedCache.Entry<List<Notice>> notices(Feed feed) {
    return notices.getEntry(
        feed,
        () ->
            stored(feed, FeedType.NOTICES, "", new TypeReference<>() {}, () -> loadNotices(feed)));
  }

  private Instant accessEnd(Feed feed) {
    return feed.operator().challenge() ? policy.challengeEnd() : Instant.MAX;
  }

  private Saved<List<Notice>> loadNotices(Feed feed) {
    return feed.request(
        FeedType.NOTICES,
        () -> {
          var rows = client.rows(feed, "TrainInformation");
          Instant now = clock.instant();
          var parsed = NoticeBatch.parse(feed.operator(), rows, now, accessEnd(feed));
          Instant refresh = now.plusSeconds(FeedTime.interval(FeedType.NOTICES, rows));
          return new Saved<>(parsed.items(), refresh, refresh);
        });
  }

  Result<Fare> fares(String from, String to) {
    var batches =
        fetch(
            FeedType.FARES,
            op -> !from.equals(to) && stations.serves(op, from) && stations.serves(op, to),
            feed -> fare(new Trip(feed, from, to)));
    return result(batches, Fare::date, null);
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
    if (!result.isEmpty()) return lasting(result, now, 7);
    Instant until = now.plus(Duration.ofDays(1));
    return new Saved<>(result, until, until);
  }

  private List<Fare> findFare(Trip trip, StationIndex.Links index) {
    var op = trip.feed().operator();
    var origins = index.codes(trip.from());
    var destinations = index.codes(trip.to());
    if (origins.isEmpty() || destinations.isEmpty()) return List.of();
    fareBudget.take();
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
            return List.of(
                new Fare(
                    op.id(),
                    op.owner(),
                    ic,
                    ticket,
                    instant(row, "dc:date"),
                    clock.instant().truncatedTo(ChronoUnit.SECONDS)));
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

  private record Batches<T>(Map<Feed, T> data, List<String> missing) {}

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
    if (active.isEmpty()) return new Batches<>(Map.of(), List.of());
    var results = new LinkedHashMap<Feed, T>();
    if (active.size() == 1) {
      var feed = active.getFirst();
      results.put(feed, get.apply(feed));
    } else {
      fetchParallel(active, get, results);
    }
    Instant finished = clock.instant();
    results.keySet().removeIf(feed -> !policy.allows(feed.operator(), finished));
    if (results.isEmpty()) throw UNAVAILABLE.exception();
    var missing =
        selected.stream()
            .filter(feed -> !feed.token().isBlank() && policy.allows(feed.operator(), finished))
            .filter(feed -> !results.containsKey(feed))
            .map(feed -> feed.operator().id())
            .toList();
    return new Batches<>(Collections.unmodifiableMap(results), missing);
  }

  private static <T> void fetchParallel(
      List<Feed> active, Function<Feed, T> get, Map<Feed, T> results) {
    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
      var calls = new LinkedHashMap<Feed, CompletableFuture<T>>();
      for (var feed : active) {
        calls.put(feed, CompletableFuture.supplyAsync(() -> get.apply(feed), workers));
      }
      for (var call : calls.entrySet()) {
        try {
          results.put(call.getKey(), call.getValue().join());
        } catch (CompletionException e) {
          if (!(e.getCause() instanceof ApiException)) throw UNAVAILABLE.exception();
        }
      }
    }
  }

  private static String source(Collection<Feed> feeds) {
    String credits =
        feeds.stream().map(f -> f.operator().credit()).collect(Collectors.joining("・"));
    return credit(credits);
  }

  private static String credit(String credits) {
    return "公共交通オープンデータセンター（ODPT）・公共交通オープンデータ協議会"
        + (credits.isEmpty() ? "" : "・" + credits)
        + " 提供データを加工";
  }

  private static <T> Result<T> result(
      Batches<List<T>> response, Function<T, Instant> stamp, Instant nextUpdateAt) {
    var batches = response.data();
    var items = batches.values().stream().flatMap(List::stream).distinct().toList();
    Instant latest =
        items.stream()
            .map(stamp)
            .filter(Objects::nonNull)
            .max(Comparator.naturalOrder())
            .orElse(null);
    return new Result<>(
        source(batches.keySet()),
        response.missing().isEmpty(),
        response.missing(),
        latest,
        items,
        nextUpdateAt);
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
