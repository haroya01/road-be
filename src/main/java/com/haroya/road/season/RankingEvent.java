package com.haroya.road.season;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.time.YearMonth;
import org.jspecify.annotations.Nullable;

record RankingEvent(ScoreCategory category, @Nullable String month) {
  static RankingEvent of(@Nullable String category, @Nullable String month, YearMonth current) {
    var metric = ScoreCategory.parse(category);
    if (metric == ScoreCategory.ALL_TIME) {
      if (month != null) throw SeasonError.MONTH.exception();
      return new RankingEvent(metric, null);
    }
    if (month == null) throw SeasonError.MONTH.exception();
    return new RankingEvent(metric, Season.parseMonth(month, current).toString());
  }

  String score() {
    return "s." + category.field;
  }

  String visible() {
    return month == null
        ? "exists (select 1 from MonthlyScore m where m.device = s.device and m.visible = true)"
        : "s.visible";
  }

  <T> TypedQuery<T> query(EntityManager em, Class<T> type, String select, String suffix) {
    String from =
        month == null
            ? " from AllTimeScore s where "
            : " from MonthlyScore s where s.seasonMonth = :month and ";
    var query = em.createQuery("select " + select + from + score() + " > 0 " + suffix, type);
    if (month != null) query.setParameter("month", month);
    return query;
  }
}
