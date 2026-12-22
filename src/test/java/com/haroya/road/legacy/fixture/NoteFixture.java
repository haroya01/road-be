package com.haroya.road.legacy.fixture;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

public record NoteFixture(JdbcTemplate jdbc, TransactionTemplate tx, UUID author) {
  public long write(Long parent, String body) {
    return tx.execute(
        status -> {
          jdbc.update(
              """
              insert into notes(device_id,parent_id,station_id,category,line_id,body,created_at)
              values(uuid_to_bin(?),?,'s000001','service','72d0b41dc2',?,utc_timestamp())
              """,
              author.toString(),
              parent,
              body);
          return jdbc.queryForObject("select last_insert_id()", Long.class);
        });
  }

  public AutoCloseable rejectHide() {
    jdbc.execute(
        "alter table notes add constraint fail_note_hide check (moderation_hidden=false or device_id!=x'"
            + author.toString().replace("-", "")
            + "')");
    return () -> jdbc.execute("alter table notes drop check fail_note_hide");
  }

  public void cleanup() {
    jdbc.update("delete from notes where device_id=uuid_to_bin(?)", author.toString());
  }
}
