package com.haroya.road.device;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.DeviceDirectory.Author;
import com.haroya.road.device.api.ProfileReview.Profile;
import com.haroya.road.device.api.Viewer;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface DeviceRepository extends JpaRepository<Device, UUID> {
  Optional<CurrentDevice> findByTokenHash(byte[] tokenHash);

  Optional<Viewer> findViewerByTokenHash(byte[] tokenHash);

  record Entry(UUID id, String nickname, String mark, boolean moderationHidden) {
    Author publicAuthor() {
      return new Author(id, moderationHidden ? "匿名" : nickname, mark);
    }
  }

  Optional<Entry> findByMark(String mark);

  Optional<Entry> findByNicknameKey(String nicknameKey);

  List<Entry> findByIdIn(Collection<UUID> ids);

  Optional<Profile> findProfileByMark(String mark);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<Profile> findLockedProfileByMark(String mark);

  @Modifying
  @Query("update Device d set d.moderationHidden = :hidden where d.mark = :mark")
  int setHidden(String mark, boolean hidden);

  boolean existsByNicknameKeyAndIdNot(String nicknameKey, UUID id);

  @Modifying
  @Query(
      """
      update Device d set d.nickname = :nickname, d.nicknameKey = :key, d.renamedAt = :now
      where d.id = :id and (d.renamedAt is null or d.renamedAt <= :cutoff)
      """)
  int rename(UUID id, String nickname, String key, LocalDateTime now, LocalDateTime cutoff);
}
