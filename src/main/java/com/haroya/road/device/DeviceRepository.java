package com.haroya.road.device;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface DeviceRepository extends JpaRepository<Device, UUID> {
  Optional<CurrentDevice> findByTokenHash(byte[] tokenHash);

  boolean existsByNicknameKeyAndIdNot(String nicknameKey, UUID id);

  @Modifying
  @Query(
      """
      update Device d set d.nickname = :nickname, d.nicknameKey = :key, d.renamedAt = :now
      where d.id = :id and (d.renamedAt is null or d.renamedAt <= :cutoff)
      """)
  int rename(UUID id, String nickname, String key, LocalDateTime now, LocalDateTime cutoff);
}
