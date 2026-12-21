package com.haroya.road.season;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.support.IntegrationTest;
import java.time.YearMonth;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@IntegrationTest
@Transactional
class PublishedSeasonsTest {
  @Autowired JdbcTemplate jdbc;
  @Autowired PublishedSeasons published;

  @Test
  void neverServesAnEditedQuestEvenAfterStartup() {
    jdbc.update("UPDATE quests SET amount = 11 WHERE id = '2026-11-ten'");
    var month = YearMonth.of(2026, 11);
    assertThatThrownBy(() -> published.current(month))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("2026-11");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE quests SET id = 'changed' WHERE id = '2026-11-ten'",
        "UPDATE quests SET amount = 11 WHERE id = '2026-11-ten'",
        "UPDATE quests SET title = 'changed' WHERE id = '2026-11-ten'",
        "UPDATE quests SET note = 'changed' WHERE id = '2026-11-odakyu'",
        "UPDATE quests SET target = 'changed' WHERE id = '2026-11-odakyu'",
        "UPDATE quests SET kind = 'rideOperator' WHERE id = '2026-11-odakyu'",
        "UPDATE season_categories SET category = 'distance' WHERE season_month = '2026-11' AND category = 'stations'",
        "DELETE FROM quests WHERE id = '2026-11-ten'",
        "DELETE FROM season_categories WHERE season_month = '2026-11'"
      })
  void startupRejectsChangesToDeployedMonths(String sql) {
    jdbc.update(sql);
    assertThatThrownBy(published::verify)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("2026-11");
  }
}
