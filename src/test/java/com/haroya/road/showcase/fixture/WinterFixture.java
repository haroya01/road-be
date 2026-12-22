package com.haroya.road.showcase.fixture;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

public final class WinterFixture {
  private WinterFixture() {}

  public static void feature(JdbcTemplate jdbc, UUID device) {
    jdbc.update(
        """
        insert into winter_entries
          (device,event_id,version,stations,participating,winter_public,featured)
        values (uuid_to_bin(?),'winter-2026',1,5,true,true,true)
        """,
        device.toString());
  }

  public static void cleanup(JdbcTemplate jdbc, UUID device) {
    jdbc.update("delete from winter_entries where device=uuid_to_bin(?)", device.toString());
  }
}
