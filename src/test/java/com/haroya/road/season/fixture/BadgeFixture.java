package com.haroya.road.season.fixture;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

public final class BadgeFixture {
  private BadgeFixture() {}

  public static void complete(JdbcTemplate jdbc, UUID device, String month, String questId) {
    jdbc.update(
        """
        insert into monthly_scores
          (device,season_month,distance,stations,day_distance,day_lines,prefectures,visible,completed_count)
        values (uuid_to_bin(?),?,100,2,100,1,1,true,1)
        """,
        device.toString(),
        month);
    jdbc.update(
        "insert into quest_completions (device,season_month,quest_id) values (uuid_to_bin(?),?,?)",
        device.toString(),
        month,
        questId);
  }

  public static void cleanup(JdbcTemplate jdbc, UUID device) {
    jdbc.update("delete from quest_completions where device=uuid_to_bin(?)", device.toString());
    jdbc.update("delete from monthly_scores where device=uuid_to_bin(?)", device.toString());
  }
}
