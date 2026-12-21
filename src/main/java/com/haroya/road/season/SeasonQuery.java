package com.haroya.road.season;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toList;

import jakarta.persistence.EntityManager;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class SeasonQuery {
  private final EntityManager em;

  SeasonQuery(EntityManager em) {
    this.em = em;
  }

  @Transactional(readOnly = true)
  List<Season> range(YearMonth first, YearMonth last) {
    String categoryQuery =
        """
        from SeasonCategory c where c.seasonMonth between :first and :last
        order by c.seasonMonth desc, c.displayOrder
        """;
    String questQuery =
        """
        from MonthlyQuest q where q.seasonMonth between :first and :last
        order by q.seasonMonth desc, q.displayOrder
        """;
    var categories =
        em
            .createQuery(categoryQuery, SeasonCategory.class)
            .setParameter("first", first.toString())
            .setParameter("last", last.toString())
            .getResultList()
            .stream()
            .collect(
                groupingBy(SeasonCategory::month, mapping(SeasonCategory::category, toList())));
    var quests =
        em
            .createQuery(questQuery, MonthlyQuest.class)
            .setParameter("first", first.toString())
            .setParameter("last", last.toString())
            .getResultList()
            .stream()
            .collect(groupingBy(MonthlyQuest::month, mapping(MonthlyQuest::definition, toList())));
    var result = new ArrayList<Season>();
    for (var m = last; !m.isBefore(first); m = m.minusMonths(1)) {
      String key = m.toString();
      result.add(
          new Season(
              key, categories.getOrDefault(key, List.of()), quests.getOrDefault(key, List.of())));
    }
    return result;
  }
}
