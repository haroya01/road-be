package com.haroya.road.showcase;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "winter_entries")
@IdClass(WinterEntry.Key.class)
@DynamicUpdate
class WinterEntry {
  record Key(UUID device, String eventId, int version) {}

  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID device;

  @Id
  @Column(length = 32)
  private String eventId;

  @Id private int version;
  private int stations;
  private boolean participating;
  private boolean winterPublic;
  private boolean featured;

  int stations() {
    return stations;
  }

  boolean participating() {
    return participating;
  }

  boolean winterPublic() {
    return winterPublic;
  }

  String featured() {
    return featured ? eventId : null;
  }

  void sync(int count) {
    stations = count;
  }

  void leave() {
    participating = false;
  }
}
