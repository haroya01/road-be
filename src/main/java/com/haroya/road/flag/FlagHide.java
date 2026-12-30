package com.haroya.road.flag;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "flag_hides")
@IdClass(FlagHide.Key.class)
class FlagHide {
  record Key(UUID viewer, long flag) {}

  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16)
  private UUID viewer;

  @Id private long flag;
  private boolean reported;

  protected FlagHide() {}

  FlagHide(UUID viewer, long flag, boolean reported) {
    this.viewer = viewer;
    this.flag = flag;
    this.reported = reported;
  }

  void report() {
    reported = true;
  }
}
