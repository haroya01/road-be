package com.haroya.road.riders;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.util.Arrays;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "observed_spent")
class ObservedSpent {
  @Embeddable
  record Key(
      @JdbcTypeCode(SqlTypes.CHAR) @Column(length = 6) String keyId,
      @JdbcTypeCode(SqlTypes.BINARY) @Column(length = 32) byte[] messageHash) {}

  @EmbeddedId private ObservedSpent.Key id;
}

@Entity
@Table(name = "observed_grants")
@IdClass(ObservedGrant.Key.class)
class ObservedGrant {
  static class Key {
    private byte[] keyHash;
    private LocalDate grantedOn;

    @Override
    public boolean equals(Object other) {
      return other instanceof Key key
          && Arrays.equals(keyHash, key.keyHash)
          && grantedOn.equals(key.grantedOn);
    }

    @Override
    public int hashCode() {
      return 31 * Arrays.hashCode(keyHash) + grantedOn.hashCode();
    }
  }

  @Id
  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 32)
  private byte[] keyHash;

  @Id private LocalDate grantedOn;

  @Column(nullable = false)
  private int granted;
}

@Entity
@Table(name = "observed_times")
class ObservedTime {
  @Embeddable
  record Key(
      @Column(length = 32) String line,
      @Column(length = 16) String station,
      @Column(length = 8) String dayKind,
      @Column(length = 16) String toward,
      LocalDate serviceDay,
      @JdbcTypeCode(SqlTypes.SMALLINT) int minute,
      @Column(length = 32) String grade,
      @Column(length = 7) String basis) {}

  @EmbeddedId private ObservedTime.Key id;

  @Column(nullable = false)
  private int seen;

  ObservedTime.Key id() {
    return id;
  }
}

@Entity
@Table(name = "observed_minutes")
class ObservedMinute {
  @Embeddable
  record Key(
      @Column(length = 32) String line,
      @Column(length = 16) String station,
      @Column(length = 8) String dayKind,
      @Column(length = 16) String toward,
      LocalDate month,
      @JdbcTypeCode(SqlTypes.SMALLINT) int minute,
      @Column(length = 32) String grade,
      @Column(length = 7) String basis) {}

  @EmbeddedId private ObservedMinute.Key id;

  @Column(nullable = false)
  private int days;
}

@Entity
@Table(name = "observed_tallies")
class ObservedTally {
  @Embeddable
  record Key(
      @Column(length = 32) String line,
      @Column(length = 16) String station,
      @Column(length = 8) String dayKind,
      @Column(length = 16) String toward,
      LocalDate month,
      @Column(length = 4) String measure,
      @Column(length = 8) String band,
      int amount) {}

  @EmbeddedId private ObservedTally.Key id;

  @Column(nullable = false)
  private int seen;
}

@Entity
@Table(name = "observed_runs")
class ObservedRun {
  @Embeddable
  record Key(
      @Column(length = 32) String line,
      @Column(length = 16) String fromStation,
      @Column(length = 16) String toStation,
      boolean fromStop,
      boolean toStop,
      @Column(length = 8) String dayKind,
      @Column(length = 8) String band,
      @Column(length = 32) String grade,
      @Column(length = 7) String basis,
      int seconds) {}

  @EmbeddedId private ObservedRun.Key id;

  @Column(nullable = false)
  private int seen;
}
