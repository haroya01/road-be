package com.haroya.road.note;

import com.haroya.road.note.api.CardReview.Detail;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface CardRepository extends JpaRepository<Card, Long> {
  Optional<Card> findByAuthorAndRequestHash(UUID author, byte[] requestHash);

  List<Card.Publication> findByAuthorOrderByPublishAtDescIdDesc(UUID author);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<Card> findByIdAndAuthor(long id, UUID author);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      "select c.author from Card c where c.id=:id and c.publishAt<=:now and c.moderationHidden=false")
  Optional<UUID> lockPublishedAuthor(long id, LocalDateTime now);

  Optional<Detail> findDetailByIdAndPublishAtLessThanEqual(long id, LocalDateTime now);

  @Query("select c.author from Card c where c.id=:id")
  Optional<UUID> findAuthor(long id);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select c.moderationHidden from Card c where c.id=:id")
  Optional<Boolean> lockHidden(long id);

  @Modifying
  @Query("update Card c set c.moderationHidden=:hidden where c.id=:id")
  int setHidden(long id, boolean hidden);
}
