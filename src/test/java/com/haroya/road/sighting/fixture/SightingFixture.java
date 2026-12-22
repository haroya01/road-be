package com.haroya.road.sighting.fixture;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

public final class SightingFixture {
  private SightingFixture() {}

  public static void approve(JdbcTemplate jdbc, UUID device) {
    jdbc.update(
        """
        insert into sightings (device_id,type_id,submitted_at,submission_day,daily_number)
        values (uuid_to_bin(?),'しなの鉄道/SR1系','2026-12-22 08:00:00','2026-12-22',1)
        """,
        device.toString());
  }

  public static void cleanup(JdbcTemplate jdbc, UUID device) {
    jdbc.update("delete from sightings where device_id=uuid_to_bin(?)", device.toString());
  }
}
