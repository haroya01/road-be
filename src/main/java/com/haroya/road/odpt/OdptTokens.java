package com.haroya.road.odpt;

import com.haroya.road.common.ApiException;
import com.haroya.road.odpt.Operator.FeedType;
import com.haroya.road.odpt.api.FeedReport;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;

final class OdptTokens
    implements com.haroya.road.odpt.api.OdptStatus, com.haroya.road.odpt.api.FeedReport {
  private static final Pattern FORMAT = Pattern.compile("[A-Za-z0-9]{16,128}");
  private static final Duration RETRY_AFTER_DENIAL = Duration.ofHours(1);
  private final String standard;
  private final String challenge;
  private final String standardFile;
  private final String challengeFile;
  private final Map<Boolean, FileTime> modified = new HashMap<>();
  private final Map<Operator, Feed> current = new HashMap<>();

  OdptTokens(String token, String challengeToken, String file) {
    this(token, challengeToken, "", file);
  }

  OdptTokens(String token, String challengeToken, String standardFile, String challengeFile) {
    standard = token.strip();
    challenge = challengeToken.strip();
    this.standardFile = standardFile;
    this.challengeFile = challengeFile;
  }

  @Override
  public synchronized State standard() {
    return state(false);
  }

  @Override
  public synchronized State challenge() {
    return state(true);
  }

  @Override
  public synchronized List<FeedReport.Feed> feeds() {
    var rows = new ArrayList<FeedReport.Feed>();
    for (var feed : current.values()) {
      for (var kind : FeedReport.Kind.values()) {
        var type = FeedType.valueOf(kind.name());
        var succeeded = feed.succeeded.get(type);
        var failed = feed.failed.get(type);
        if (succeeded != null || failed != null)
          rows.add(new FeedReport.Feed(feed.operator.owner(), kind, succeeded, failed));
      }
    }
    rows.sort(
        Comparator.comparing(FeedReport.Feed::failing)
            .reversed()
            .thenComparing(FeedReport.Feed::owner)
            .thenComparing(FeedReport.Feed::kind));
    return List.copyOf(rows);
  }

  private State state(boolean isChallenge) {
    String token = read(isChallenge);
    if (token.isEmpty()) return State.MISSING;
    boolean denied =
        current.values().stream()
            .anyMatch(
                feed ->
                    feed.operator.challenge() == isChallenge
                        && token.equals(feed.token)
                        && (feed.retryAt != null || feed.recheck));
    return denied ? State.REJECTED : State.PRESENT;
  }

  static final class Feed {
    private final Operator operator;
    private final String token;
    private final InstantSource clock;
    private final FeedPolicy policy;
    private volatile Instant retryAt;
    private volatile boolean recheck;
    private final Map<FeedType, Instant> pauses = new ConcurrentHashMap<>();
    private final Map<FeedType, Instant> succeeded = new ConcurrentHashMap<>();
    private final Map<FeedType, Instant> failed = new ConcurrentHashMap<>();

    boolean canReuse() {
      return available() && !recheck;
    }

    Instant retryAt(FeedType type) {
      return pauses.getOrDefault(type, Instant.MIN);
    }

    <T> T request(FeedType type, Supplier<T> load) {
      if (clock.instant().isBefore(retryAt(type))) throw OdptError.UNAVAILABLE.exception();
      try {
        T value = load.get();
        recheck = false;
        succeeded.put(type, clock.instant());
        return value;
      } catch (ApiException e) {
        failed.put(type, clock.instant());
        pauses.put(type, clock.instant().plusSeconds(type.minimumSeconds()));
        throw e;
      }
    }

    private Feed(Operator operator, String token, InstantSource clock, FeedPolicy policy) {
      this.operator = operator;
      this.token = token;
      this.clock = clock;
      this.policy = policy;
    }

    Operator operator() {
      return operator;
    }

    String token() {
      return token;
    }

    boolean available() {
      return !token.isBlank() && retryAt == null && policy.allows(operator, clock.instant());
    }

    void deny() {
      retryAt = clock.instant().plus(RETRY_AFTER_DENIAL);
    }

    private boolean retryDue() {
      return retryAt != null && !clock.instant().isBefore(retryAt);
    }
  }

  synchronized List<Feed> feeds(List<Operator> operators, InstantSource clock, FeedPolicy policy) {
    String challengeToken = read(true);
    String standardToken = read(false);
    var feeds = new ArrayList<Feed>();
    for (var operator : operators) {
      String token = operator.challenge() ? challengeToken : standardToken;
      var feed = current.get(operator);
      boolean recheck = feed != null && feed.retryDue();
      if (feed == null || !feed.token().equals(token) || recheck) {
        feed = new Feed(operator, token, clock, policy);
        feed.recheck = recheck;
        current.put(operator, feed);
      }
      feeds.add(feed);
    }
    return feeds;
  }

  synchronized String stationKey(boolean challenge) {
    return read(challenge);
  }

  private String read(boolean isChallenge) {
    String file = isChallenge ? challengeFile : standardFile;
    if (file.isBlank()) return isChallenge ? challenge : standard;
    try {
      Path path = Path.of(file);
      if (!Files.isRegularFile(path)) return "";
      var stamp = Files.getLastModifiedTime(path);
      if (!stamp.equals(modified.put(isChallenge, stamp))) {
        current.keySet().removeIf(op -> op.challenge() == isChallenge);
      }
      try (var in = Files.newInputStream(path)) {
        byte[] bytes = in.readNBytes(257);
        String value = new String(bytes, StandardCharsets.UTF_8).strip();
        return bytes.length <= 256 && FORMAT.matcher(value).matches() ? value : "";
      }
    } catch (IOException | IllegalArgumentException | SecurityException e) {
      return "";
    }
  }
}
