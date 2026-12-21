package com.haroya.road.note;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface CardRepository extends JpaRepository<Card, Long> {
  Optional<Card> findByAuthorAndRequestHash(UUID author, byte[] requestHash);
}
