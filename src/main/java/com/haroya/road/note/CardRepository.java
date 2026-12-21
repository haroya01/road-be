package com.haroya.road.note;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

interface CardRepository extends JpaRepository<Card, Long> {
  Optional<Card> findByAuthorAndRequestHash(UUID author, byte[] requestHash);

  List<Card.Publication> findByAuthorOrderByIdDesc(UUID author);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<Card> findByIdAndAuthor(long id, UUID author);
}
