package com.haroya.road.sighting;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "sightings")
class Sighting {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private long id;

  @JdbcTypeCode(SqlTypes.BINARY)
  @Column(length = 16, nullable = false)
  private UUID deviceId;

  @Column(length = 80, nullable = false)
  private String typeId;

  private Instant takenAt;

  @Column(nullable = false)
  private Instant submittedAt;

  @Column(nullable = false)
  private LocalDate submissionDay;

  @Column(nullable = false)
  private int dailyNumber;

  protected Sighting() {}

  record Submission(UUID device, String typeId, Instant takenAt, Instant submittedAt) {
    LocalDate day() {
      return submittedAt.atZone(ZoneId.of("Asia/Tokyo")).toLocalDate();
    }
  }

  Sighting(Submission submission, int number) {
    deviceId = submission.device();
    typeId = submission.typeId();
    takenAt = submission.takenAt();
    submittedAt = submission.submittedAt();
    submissionDay = submission.day();
    dailyNumber = number;
  }

  long id() {
    return id;
  }

  record PublicItem(@JsonFormat(shape = JsonFormat.Shape.STRING) long id, String typeId) {}

  record Item(
      String id,
      String typeId,
      String status,
      Instant takenAt,
      Instant submittedAt,
      Instant decidedAt) {}

  Item item() {
    return new Item(Long.toString(id), typeId, "approved", takenAt, submittedAt, submittedAt);
  }
}
