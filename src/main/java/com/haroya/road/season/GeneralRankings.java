package com.haroya.road.season;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.DeviceLifecycle;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.BlockList;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class GeneralRankings {
  private static final int TOP = 10;
  private static final int MAX_ENTRIES = 100;
  private static final String ELIGIBLE =
      "and not exists (select 1 from RankingExclusion x where x.device = s.device) ";

  private final EntityManager em;
  private final DeviceDirectory devices;
  private final BlockList blocks;
  private final Clock clock;
  private final DeviceLifecycle lifecycle;

  GeneralRankings(
      DeviceLifecycle lifecycle,
      EntityManager em,
      DeviceDirectory devices,
      BlockList blocks,
      Clock clock) {
    this.lifecycle = lifecycle;
    this.em = em;
    this.devices = devices;
    this.blocks = blocks;
    this.clock = clock;
  }

  record Ranking(
      String category,
      @Nullable String month,
      long participants,
      List<Entry> entries,
      @Nullable Me me) {}

  record Entry(long rank, String mark, String nickname, Number value) {}

  record Me(
      Number value,
      @Nullable Long rank,
      @Nullable Double percentile,
      @JsonProperty("public") boolean published,
      boolean excluded) {}

  private record Row(UUID device, Number value) {}

  private record Place(long rank, Number value) {}

  private record Mine(Number value, boolean visible) {}

  private record Counts(long participants, long higher) {}

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  Ranking board(Viewer viewer, RankingEvent event, @Nullable BigDecimal comparison) {
    var metric = event.category();
    Number local =
        viewer.isAnonymous() && comparison != null ? metric.comparison(comparison) : null;
    var entries = entries(leaders(viewer, event));
    var mine = viewer.isAnonymous() ? null : mine(viewer.id(), event);
    Number value = mine == null ? local : mine.value();
    var counts = counts(event, value);
    var me = position(viewer, mine, value, counts);
    return new Ranking(metric.field, event.month(), counts.participants(), entries, me);
  }

  private List<Entry> entries(Map<UUID, Place> rows) {
    return devices.findAll(rows.keySet()).stream()
        .map(
            author -> {
              var place = rows.get(author.id());
              return new Entry(place.rank(), author.mark(), author.nickname(), place.value());
            })
        .toList();
  }

  private @Nullable Mine mine(UUID device, RankingEvent event) {
    return event
        .query(em, Mine.class, event.score() + ", " + event.visible(), "and s.device = :device")
        .setParameter("device", device)
        .getSingleResultOrNull();
  }

  private Counts counts(RankingEvent event, @Nullable Number value) {
    return event
        .query(
            em,
            Counts.class,
            "count(*), count(case when " + event.score() + " > :value then 1 end)",
            ELIGIBLE)
        .setParameter("value", value == null ? event.category().comparison(BigDecimal.ZERO) : value)
        .getSingleResult();
  }

  private @Nullable Me position(
      Viewer viewer, @Nullable Mine mine, @Nullable Number value, Counts counts) {
    if (mine != null && em.find(RankingExclusion.class, viewer.id()) != null) {
      return new Me(mine.value(), null, null, mine.visible(), true);
    }
    if (viewer.isAnonymous() && counts.participants() < QuestRankings.MINIMUM) return null;
    if (value == null || value.doubleValue() == 0 || counts.participants() == 0) return null;
    Long rank = mine != null && counts.higher() < TOP ? counts.higher() + 1 : null;
    return new Me(
        value,
        rank,
        counts.higher() * 100.0 / counts.participants(),
        mine != null && mine.visible(),
        false);
  }

  private Map<UUID, Place> leaders(Viewer viewer, RankingEvent event) {
    String value = event.score();
    String order = " order by " + value + " desc, s.device";
    var top =
        event
            .query(em, Number.class, value, ELIGIBLE + order)
            .setMaxResults(QuestRankings.MINIMUM)
            .getResultList();
    var leaders = new LinkedHashMap<UUID, Place>();
    if (top.size() < QuestRankings.MINIMUM) return leaders;
    var rows =
        event
            .query(
                em,
                Row.class,
                "s.device, " + value,
                ELIGIBLE
                    + "and %s >= :cutoff and %s and s.device not in :hidden"
                        .formatted(value, event.visible())
                    + order)
            .setParameter("cutoff", top.get(TOP - 1))
            .setParameter("hidden", blocks.hiddenBy(viewer))
            .setMaxResults(MAX_ENTRIES)
            .getResultList();
    for (var row : rows)
      leaders.put(row.device(), new Place(top.indexOf(row.value()) + 1L, row.value()));
    return leaders;
  }

  @Transactional(isolation = Isolation.REPEATABLE_READ)
  void report(CurrentDevice reporter, RankingEvent event, @Nullable String mark) {
    if (mark == null || mark.equals(reporter.mark())) throw SeasonError.TARGET.exception();
    UUID subject = lifecycle.lockTarget(reporter, mark).orElseThrow(SeasonError.TARGET::exception);
    var key =
        new RankingReport.Key(
            reporter.id(),
            subject,
            event.month() == null ? "" : event.month(),
            event.category().field);
    var place = leaders(new Viewer(reporter.id(), reporter.mark()), event).get(subject);
    if (place == null) {
      if (em.createQuery(
                  "select r.id from RankingReport r where r.reporter=:reporter and r.subject=:subject and r.seasonMonth=:month and r.category=:category",
                  Long.class)
              .setParameter("reporter", key.reporter())
              .setParameter("subject", key.subject())
              .setParameter("month", key.seasonMonth())
              .setParameter("category", key.category())
              .getSingleResultOrNull()
          != null) return;
      throw SeasonError.TARGET.exception();
    }
    em.createQuery(
            """
        insert into RankingReport (reporter,subject,seasonMonth,category,score,reportedAt)
        values (:reporter,:subject,:month,:category,:score,:now)
        on conflict do update set reporter = excluded.reporter
        """)
        .setParameter("reporter", key.reporter())
        .setParameter("subject", key.subject())
        .setParameter("month", key.seasonMonth())
        .setParameter("category", key.category())
        .setParameter("score", new BigDecimal(place.value().toString()))
        .setParameter("now", clock.instant())
        .executeUpdate();
  }
}
