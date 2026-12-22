package com.haroya.road.note.fixture;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

public record CardFixture(JdbcTemplate jdbc, UUID author) {
  public long publish(Instant at, String message) {
    jdbc.update(
        """
        insert into cards(author,request_hash,fingerprint,kind,set_label,message,show_photos,back_photo_count,publish_at)
        values(uuid_to_bin(?),random_bytes(32),random_bytes(32),'story','<label>',?,true,1,?)
        """,
        author.toString(),
        message,
        LocalDateTime.ofInstant(at, ZoneOffset.UTC));
    long id =
        jdbc.queryForObject(
            "select id from cards where author=uuid_to_bin(?)", Long.class, author.toString());
    jdbc.update(
        "insert into card_images(card_id,role,position,object_key) values(?,'back',0,?)",
        id,
        "cards/" + id + "/back-0.jpg");
    return id;
  }

  public AutoCloseable rejectHide() {
    jdbc.execute(
        "alter table cards add constraint fail_card_hide check (moderation_hidden=false or author!=x'"
            + author.toString().replace("-", "")
            + "')");
    return () -> jdbc.execute("alter table cards drop check fail_card_hide");
  }

  public void cleanup() {
    jdbc.update("delete from cards where author=uuid_to_bin(?)", author.toString());
  }
}
