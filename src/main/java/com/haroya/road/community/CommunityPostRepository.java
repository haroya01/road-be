package com.haroya.road.community;

import jakarta.persistence.LockModeType;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface CommunityPostRepository extends JpaRepository<CommunityPost, Long> {
  @Query(
      """
      select p.deviceId from CommunityPost p where p.id = :id and not exists
        (select 1 from CommunityBlock b where b.blocker = :viewer and b.blocked = p.deviceId)
      """)
  Optional<UUID> unblockedAuthor(long id, UUID viewer);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from CommunityPost p where p.id = :id")
  Optional<CommunityPost> lock(long id);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      "select p from CommunityPost p where p.id=(select child.parentId from CommunityPost child where child.id=:id)")
  Optional<CommunityPost> lockParent(long id);

  record Latest(long postNumber, Instant createdAt, Instant expiresAt) {
    private static final Duration COOLDOWN = Duration.ofSeconds(5);

    long next(Instant now) {
      if (expiresAt.isAfter(now) && createdAt.plus(COOLDOWN).isAfter(now)) {
        throw CommunityError.COOLDOWN.exception();
      }
      return postNumber + 1;
    }
  }

  Optional<Latest> findFirstByDeviceIdOrderByPostNumberDesc(UUID deviceId);
}
