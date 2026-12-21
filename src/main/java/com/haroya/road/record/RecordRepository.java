package com.haroya.road.record;

import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface RecordRepository extends JpaRepository<DeviceRecord, UUID> {
  record StoredContent(String ridden, String visited, String journeys, LocalDateTime updatedAt) {}

  Optional<StoredContent> findContentByDevice(UUID device);

  @Query("select r.updatedAt from DeviceRecord r where r.device = :device")
  Optional<LocalDateTime> updatedAtOf(UUID device);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select r.device from DeviceRecord r where r.device = :device")
  Optional<UUID> lockDevice(UUID device);

  @Query("select r.revision from DeviceRecord r where r.device = :device")
  Optional<Long> revisionOf(UUID device);

  @Modifying
  @Query(
      """
      update DeviceRecord r set r.ridden = :ridden, r.visited = :visited, r.journeys = :journeys,
        r.updatedAt = :now, r.revision = r.revision + 1
      where r.device = :device and r.revision = :revision and r.updatedAt <= :cutoff
      """)
  int replace(
      UUID device,
      long revision,
      String ridden,
      String visited,
      String journeys,
      LocalDateTime now,
      LocalDateTime cutoff);

  @Modifying
  @Query("delete from DeviceRecord r where r.device = :device")
  int withdraw(UUID device);
}
