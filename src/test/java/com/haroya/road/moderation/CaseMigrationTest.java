package com.haroya.road.moderation;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.support.IntegrationTest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

@IntegrationTest
class CaseMigrationTest {
  @Autowired JdbcTemplate jdbc;

  private void migrate(String suffix) throws Exception {
    try (var paths = Files.list(Path.of("src/main/resources/db/migration"))) {
      var path =
          paths
              .filter(p -> p.toString().endsWith("__" + suffix + ".sql"))
              .findFirst()
              .orElseThrow();
      var sql =
          Files.readString(path)
              .replaceAll(
                  "\\b(devices|people_flags|flag_photos|flag_receipts|flag_days|community_posts|reports|moderation_cases|moderation_decisions)\\b",
                  "prior_$1")
              .replace("CONSTRAINT ", "CONSTRAINT prior_");
      new ResourceDatabasePopulator(new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8)))
          .execute(jdbc.getDataSource());
    }
  }

  @Test
  void migratesDistinctReportersIncludingMissingTargetsAndAlignsEveryExistingSource()
      throws Exception {
    try {
      for (String migration :
          new String[] {
            "devices",
            "moderation_reports",
            "moderation_report_count",
            "flag_plant",
            "community_posts",
            "flag_days",
            "device_moderation_hidden",
            "flag_moderation_hidden"
          }) {
        migrate(migration);
      }
      seed();
      migrate("moderation_cases");
      verifyCases();
    } finally {
      for (String name :
          new String[] {
            "moderation_decisions",
            "moderation_cases",
            "reports",
            "community_posts",
            "flag_receipts",
            "flag_days",
            "flag_photos",
            "people_flags",
            "devices"
          }) {
        jdbc.execute("drop table if exists prior_" + name);
      }
    }
  }

  private void seed() {
    for (int i = 1; i <= 5; i++) {
      jdbc.update(
          """
        insert into prior_devices (id,token_hash,nickname,nickname_key,mark,created_at)
        values(?,?,?,?,?,now())
        """,
          i,
          i,
          i,
          i,
          "000000000000000" + i);
      jdbc.update(
          """
        insert into prior_people_flags(id,author,request_hash,station,title,body,created_at)
        values(?,1,?,'station','title','body',now())
        """,
          i,
          i);
      jdbc.update(
          """
        insert into prior_community_posts(id,device_id,post_number,line_id,kind,body,created_at,expires_at)
        values(?,1,?,'line','murmur','body',now(),now())
        """,
          i,
          i);
    }
    for (String kind : new String[] {"profile", "flag", "community"}) {
      for (int count : new int[] {3, 4, 5, 6}) {
        for (int n = 1; n <= Math.min(count, 5); n++) {
          jdbc.update(
              """
            insert into prior_reports(reporter,kind,target,reason,note,created_at)
            values(?,?,?,'spam','original',timestampadd(second,?, '2026-01-01 00:00:00'))
            """,
              n,
              kind,
              kind.equals("profile") ? "000000000000000" + count : Integer.toString(count),
              n);
        }
      }
    }
  }

  private void verifyCases() {
    assertThat(jdbc.queryForObject("select count(*) from prior_moderation_cases", Integer.class))
        .isEqualTo(12);
    assertThat(
            jdbc.queryForObject(
                """
      select count(*) from prior_moderation_cases c join
      (select kind,target,count(*) n,min(created_at) first_at,max(created_at) last_at from prior_reports group by kind,target) r using(kind,target)
      where c.total_count=r.n and c.pending_count=r.n and c.round_no=1 and c.version=r.n
      and c.first_at=r.first_at and c.last_at=r.last_at and (c.hidden_by='AUTO')=(r.n>=4)
      """,
                Integer.class))
        .isEqualTo(12);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from prior_reports where round_no<>1 or reason<>'spam' or note<>'original'",
                Integer.class))
        .isZero();
    for (String table : new String[] {"devices", "community_posts", "people_flags"}) {
      String key = table.equals("devices") ? "mark" : "id";
      assertThat(
              jdbc.queryForObject(
                  "select count(*) from prior_"
                      + table
                      + " where moderation_hidden <> ("
                      + key
                      + " >= 4)",
                  Integer.class))
          .isZero();
    }
  }
}
