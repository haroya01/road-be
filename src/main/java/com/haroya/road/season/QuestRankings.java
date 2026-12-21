package com.haroya.road.season;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.BlockList;
import com.haroya.road.record.api.PublicRecords;
import jakarta.persistence.EntityManager;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class QuestRankings {
  static final String CATEGORY = "monthlyQuests";
  private static final int MINIMUM = 100;
  private static final String PARTICIPANTS =
      """
      from MonthlyScore s
      where s.seasonMonth = :month and s.visible = true and s.completedCount > 0
      and not exists (select 1 from RankingExclusion x where x.device = s.device)
      """;

  private final EntityManager em;
  private final PublicRecords records;
  private final BlockList blocks;
  private final DeviceDirectory devices;

  QuestRankings(
      EntityManager em, PublicRecords records, BlockList blocks, DeviceDirectory devices) {
    this.em = em;
    this.records = records;
    this.blocks = blocks;
    this.devices = devices;
  }

  record Ranking(
      String category,
      String month,
      long participants,
      List<Entry> entries,
      @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Me me) {}

  record Entry(long rank, String mark, String nickname, int value) {}

  record Me(int value, long rank, double percentile, @JsonProperty("public") boolean published) {}

  private record Bucket(int value, long size) {}

  private record Distribution(List<Bucket> buckets) {
    long higher(int value) {
      return buckets.stream().filter(b -> b.value() > value).mapToLong(Bucket::size).sum();
    }
  }

  private record Row(UUID device, int value) {}

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  Ranking monthly(Viewer viewer, String month) {
    var distribution = distribution(month);
    long participants = distribution.higher(0);
    if (participants < MINIMUM
        || viewer.isAnonymous()
        || records.summary(viewer.id()).isEmpty()
        || em.find(RankingExclusion.class, viewer.id()) != null) {
      return new Ranking(CATEGORY, month, participants, List.of(), null);
    }

    var hidden = blocks.hiddenBy(viewer);
    var rows = new LinkedHashMap<UUID, Integer>();
    for (var row : window(month, hidden, Window.TOP, null)) rows.put(row.device(), row.value());

    var mine = myRow(viewer.id(), month);
    Me me = null;
    if (mine != null) {
      long higher = distribution.higher(mine.value());
      me = new Me(mine.value(), higher + 1, higher * 100.0 / participants, true);
      for (var row : window(month, hidden, Window.BEFORE, mine).reversed())
        rows.put(row.device(), row.value());
      rows.put(mine.device(), mine.value());
      for (var row : window(month, hidden, Window.AFTER, mine)) rows.put(row.device(), row.value());
    }

    var entries =
        devices.findAll(rows.keySet()).stream()
            .map(
                author -> {
                  int value = rows.get(author.id());
                  return new Entry(
                      distribution.higher(value) + 1, author.mark(), author.nickname(), value);
                })
            .toList();
    return new Ranking(CATEGORY, month, participants, entries, me);
  }

  private Distribution distribution(String month) {
    return new Distribution(
        em.createQuery(
                "select s.completedCount, count(*) " + PARTICIPANTS + " group by s.completedCount",
                Bucket.class)
            .setParameter("month", month)
            .getResultList());
  }

  private @Nullable Row myRow(UUID device, String month) {
    return em.createQuery(
            """
                select s.device, s.completedCount from MonthlyScore s
                where s.device = :device and s.seasonMonth = :month
                and s.visible = true and s.completedCount > 0
                """,
            Row.class)
        .setParameter("device", device)
        .setParameter("month", month)
        .getSingleResultOrNull();
  }

  private enum Window {
    TOP("order by s.completedCount desc, s.device", 3),
    BEFORE(
        """
        and (s.completedCount > :value or (s.completedCount = :value and s.device < :device))
        order by s.completedCount, s.device desc
        """,
        2),
    AFTER(
        """
        and (s.completedCount < :value or (s.completedCount = :value and s.device > :device))
        order by s.completedCount desc, s.device
        """,
        2);

    final String clause;
    final int limit;

    Window(String clause, int limit) {
      this.clause = clause;
      this.limit = limit;
    }
  }

  private List<Row> window(String month, Set<UUID> hidden, Window window, @Nullable Row mine) {
    var query =
        em.createQuery(
                "select s.device, s.completedCount "
                    + PARTICIPANTS
                    + " and s.device not in :hidden "
                    + window.clause,
                Row.class)
            .setParameter("month", month)
            .setParameter("hidden", hidden)
            .setMaxResults(window.limit);
    if (mine != null)
      query.setParameter("value", mine.value()).setParameter("device", mine.device());
    return query.getResultList();
  }
}
