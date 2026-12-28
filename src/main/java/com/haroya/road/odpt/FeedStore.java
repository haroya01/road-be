package com.haroya.road.odpt;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

@Repository
class FeedStore {
  private final EntityManager em;
  private final ObjectMapper mapper;

  FeedStore(EntityManager em, ObjectMapper mapper) {
    this.em = em;
    this.mapper = mapper;
  }

  record Saved<T>(T value, Instant freshUntil, Instant discardAt) {
    static <T> Saved<T> weekly(T value, Instant now) {
      return new Saved<>(value, now.plus(Duration.ofDays(7)), now.plus(Duration.ofDays(90)));
    }
  }

  @Transactional(readOnly = true)
  <T> Saved<T> read(StoredFeed.Key key, TypeReference<T> type) {
    var row = em.find(StoredFeed.class, key);
    if (row == null) return null;
    try {
      var reader = mapper.readerFor(type);
      if (!key.kind().equals("TRAINS") && !key.kind().equals("NOTICES")) {
        reader = reader.with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES);
      }
      T value =
          reader
              .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
              .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
              .readValue(row.payload);
      if (value == null
          || (value instanceof List<?> items && items.stream().anyMatch(java.util.Objects::isNull)))
        return null;
      return new Saved<>(value, row.freshUntil, row.discardAt);
    } catch (JacksonException invalid) {
      return null;
    }
  }

  @Transactional
  void save(StoredFeed.Key key, Saved<?> data) {
    em.createQuery(
            """
        insert into StoredFeed (operatorId, challenge, kind, stationPair, payload, freshUntil, discardAt)
        values (:operator, :challenge, :kind, :pair, :payload, :fresh, :discard)
        on conflict do update set payload = excluded.payload, freshUntil = excluded.freshUntil,
          discardAt = excluded.discardAt
        """)
        .setParameter("operator", key.operatorId())
        .setParameter("challenge", key.challenge())
        .setParameter("kind", key.kind())
        .setParameter("pair", key.stationPair())
        .setParameter("payload", mapper.writeValueAsString(data.value()))
        .setParameter("fresh", data.freshUntil())
        .setParameter("discard", data.discardAt())
        .executeUpdate();
  }

  @Transactional
  void saveDelays(boolean challenge, List<LineDelays.Estimate> estimates) {
    for (var estimate : estimates) DelayBucket.save(em, challenge, estimate);
  }

  @Transactional(readOnly = true)
  List<DelayBucket.Point> delays(String line, Instant from, Instant now) {
    return em
        .createQuery(
            """
      from DelayBucket where line=:line and bucket>=:start and bucket<=:end and observedAt<=:now
      order by bucket,railway,direction
      """,
            DelayBucket.class)
        .setParameter("line", line)
        .setParameter("start", from)
        .setParameter("end", DelayBucket.start(now))
        .setParameter("now", now)
        .getResultList()
        .stream()
        .map(DelayBucket::point)
        .toList();
  }

  @Transactional
  void deleteDelays(Instant cutoff) {
    em.createQuery("delete from DelayBucket where observedAt<=:cutoff")
        .setParameter("cutoff", cutoff)
        .executeUpdate();
  }

  @Transactional
  void addSteps(boolean challenge, Map<DelayStep.Key, Integer> steps) {
    steps.forEach((key, trains) -> DelayStep.add(em, challenge, key, trains));
  }

  @Transactional
  void deleteSteps(LocalDate cutoff) {
    em.createQuery("delete from DelayStep where day <= :cutoff")
        .setParameter("cutoff", cutoff)
        .executeUpdate();
  }

  @Transactional
  void deleteChallenge() {
    em.createQuery("delete from DelayStep where challenge = true").executeUpdate();
    em.createQuery("delete from DelayBucket where challenge = true").executeUpdate();
    em.createQuery("delete from StoredFeed where challenge = true").executeUpdate();
  }

  @Transactional
  void deleteExpired(Instant now) {
    em.createQuery("delete from StoredFeed where discardAt <= :now")
        .setParameter("now", now)
        .executeUpdate();
  }
}

@Entity
@Table(name = "odpt_feeds")
@IdClass(StoredFeed.Key.class)
class StoredFeed {
  record Key(String operatorId, boolean challenge, String kind, String stationPair) {}

  @Id
  @Column(length = 64)
  private String operatorId;

  @Id private boolean challenge;

  @Id
  @Column(length = 32)
  private String kind;

  @Id
  @Column(length = 64)
  private String stationPair;

  @Column(columnDefinition = "longtext")
  String payload;

  Instant freshUntil;
  Instant discardAt;
}

@Component
@EnableScheduling
class FeedCleanup {
  private final FeedStore store;
  private final Clock clock;
  private final FeedPolicy policy;

  FeedCleanup(FeedStore store, Clock clock, FeedPolicy policy) {
    this.policy = policy;
    this.store = store;
    this.clock = clock;
  }

  @Scheduled(initialDelay = 1, fixedDelay = 24, timeUnit = TimeUnit.HOURS)
  void run() {
    Instant now = clock.instant();
    if (!now.isBefore(policy.challengeEnd())) store.deleteChallenge();
    store.deleteDelays(now.minus(Duration.ofDays(30)));
    store.deleteSteps(LocalDate.ofInstant(now, DelaySteps.TOKYO).minusDays(30));
    if (!policy.once()) store.deleteExpired(now);
  }
}
