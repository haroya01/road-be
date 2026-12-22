package com.haroya.road.community;

import com.haroya.road.community.api.PostReview;
import jakarta.persistence.LockModeType;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface CommunityPostRepository extends JpaRepository<CommunityPost, Long> {
  @Query(
      """
      select p.deviceId from CommunityPost p where p.id = :id and not exists
        (select 1 from CommunityBlock b where b.blocker = :viewer and b.blocked = p.deviceId)
      """)
  Optional<UUID> unblockedAuthor(long id, UUID viewer);

  @Query("select p.deviceId from CommunityPost p where p.id=:id")
  Optional<UUID> author(long id);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from CommunityPost p where p.id = :id")
  Optional<CommunityPost> lock(long id);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      "select p from CommunityPost p where p.id=(select child.parentId from CommunityPost child where child.id=:id)")
  Optional<CommunityPost> lockParent(long id);

  record Review(
      String body, String status, Long parentId, Instant expiresAt, boolean moderationHidden) {
    PostReview.Detail detail() {
      return new PostReview.Detail(body, status, parentId != null, expiresAt, moderationHidden);
    }
  }

  Optional<Review> findReviewById(long id);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<Review> findLockedReviewById(long id);

  @Modifying
  @Query("update CommunityPost p set p.moderationHidden = :hidden where p.id = :id")
  int setHidden(long id, boolean hidden);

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
