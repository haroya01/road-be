package com.haroya.road.moderation.fixture;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

public final class ReportFixture {
  private ReportFixture() {}

  public static void cleanup(JdbcTemplate jdbc, UUID reporter) {
    jdbc.update(
        """
      delete from moderation_decisions where case_number in
      (select c.case_number from moderation_cases c join reports r using(kind,target)
      where r.reporter=uuid_to_bin(?))
      """,
        reporter.toString());
    jdbc.update(
        """
      delete from moderation_cases where (kind,target) in
      (select kind,target from reports where reporter=uuid_to_bin(?))
      """,
        reporter.toString());
    jdbc.update("delete from reports where reporter=uuid_to_bin(?)", reporter.toString());
  }
}
