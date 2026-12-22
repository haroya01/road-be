package com.haroya.road.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.device.fixture.DeviceFixture;
import com.haroya.road.storage.api.PhotoObjects;
import com.haroya.road.support.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;

@IntegrationTest
class ErasedPhotosTest {
  @Autowired PhotoCleanup cleanup;
  @Autowired TestClock clock;
  @Autowired PhotoObjects objects;
  @Autowired TestS3 s3;
  @Autowired JdbcTemplate jdbc;

  @Test
  void failedPostCommitDeletionIsRetriedByTheSweep(@LocalServerPort int port) {
    var api = RestClient.create("http://localhost:" + port + "/api");
    var user = DeviceFixture.issue(jdbc, UUID.randomUUID().toString().substring(0, 10));
    String mark = user.get("mark").asString();
    jdbc.update(
        "insert into people_flags(author,request_hash,station,title,body,created_at) select id,random_bytes(32),'s','title','body',utc_timestamp() from devices where mark=?",
        mark);
    long flag =
        jdbc.queryForObject(
            "select f.id from people_flags f join devices d on d.id=f.author where d.mark=?",
            Long.class,
            mark);
    String key = "flags/" + flag + "/" + UUID.randomUUID() + ".jpg";
    objects.put(key, new byte[] {1});
    try {
      jdbc.update("insert into flag_photos values(?,?)", flag, key);
      s3.failNext(DeleteObjectRequest.class);
      var response =
          api.delete()
              .uri("/me")
              .headers(h -> h.setBearerAuth(user.get("token").asString()))
              .retrieve()
              .toBodilessEntity();
      assertThat(response.getStatusCode().value()).isEqualTo(204);
      assertThat(
              jdbc.queryForObject(
                  "select count(*) from flag_photos where flag=?", Integer.class, flag))
          .isZero();
      assertThat(s3.keys(key)).containsExactly(key);
      clock.set(Instant.parse("2034-01-01T00:00:00Z"));
      cleanup.run();
      assertThat(s3.keys(key)).isEmpty();
    } finally {
      objects.delete(key);
      jdbc.update("delete from flag_photos where flag=?", flag);
      jdbc.update("delete from people_flags where id=?", flag);
      jdbc.update("delete from devices where mark=?", mark);
    }
  }

  @Test
  void pendingSurvivesAndRetentionStartsAtLaterOfClosureAndErasure() {
    String number = UUID.randomUUID().toString();
    String key = "flags/1/" + UUID.randomUUID() + ".jpg";
    var now = Instant.parse("2034-01-01T00:00:00Z");
    objects.put(key, new byte[] {1});
    jdbc.update(
        "insert into moderation_cases(case_number,kind,target,total_count,pending_count,round_no,version,hidden_by) values(uuid_to_bin(?),'flag',?,1,1,1,1,'NONE')",
        number,
        number);
    try {
      jdbc.update(
          "insert into case_evidence values(uuid_to_bin(?),0,'body',?,?)",
          number,
          key,
          LocalDateTime.ofInstant(now, ZoneOffset.UTC));
      jdbc.update(
          "insert into reports(reporter,kind,target,reason,note,created_at) values(null,'flag',?,'spam','memo',?)",
          number,
          LocalDateTime.ofInstant(now, ZoneOffset.UTC));
      clock.set(now.plus(Duration.ofDays(120)));
      cleanup.run();
      assertThat(s3.keys(key)).containsExactly(key);
      jdbc.update(
          "update moderation_cases set pending_count=0,round_no=2 where case_number=uuid_to_bin(?)",
          number);
      jdbc.update(
          "insert into moderation_decisions(case_number,round_no,decision,previous_hidden_by,decided_at) values(uuid_to_bin(?),1,'CLOSE','NONE',?)",
          number,
          LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
      Instant boundary = clock.instant().plus(Duration.ofDays(90));
      clock.set(boundary.minusMillis(1));
      cleanup.run();
      assertThat(s3.keys(key)).containsExactly(key);
      assertThat(
              jdbc.queryForObject("select note from reports where target=?", String.class, number))
          .isEqualTo("memo");
      clock.set(boundary);
      s3.failNext(DeleteObjectRequest.class);
      cleanup.run();
      assertThat(rows(number)).isZero();
      assertThat(
              jdbc.queryForObject(
                  "select reason from reports where target=? and note is null",
                  String.class,
                  number))
          .isEqualTo("spam");
      assertThat(s3.keys(key)).containsExactly(key);
      cleanup.run();
      assertThat(s3.keys(key)).isEmpty();
      jdbc.update(
          "insert into case_evidence values(uuid_to_bin(?),0,null,null,?)",
          number,
          LocalDateTime.ofInstant(boundary, ZoneOffset.UTC));
      clock.set(boundary.plus(Duration.ofDays(90)).minusMillis(1));
      cleanup.run();
      assertThat(rows(number)).isOne();
      clock.set(boundary.plus(Duration.ofDays(90)));
      cleanup.run();
      assertThat(rows(number)).isZero();
    } finally {
      jdbc.update("delete from reports where target=?", number);
      jdbc.update("delete from moderation_decisions where case_number=uuid_to_bin(?)", number);
      jdbc.update("delete from moderation_cases where case_number=uuid_to_bin(?)", number);
      objects.delete(key);
    }
  }

  int rows(String number) {
    return jdbc.queryForObject(
        "select count(*) from case_evidence where case_number=uuid_to_bin(?)",
        Integer.class,
        number);
  }
}
