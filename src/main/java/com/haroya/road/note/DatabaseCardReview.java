package com.haroya.road.note;

import com.haroya.road.note.api.CardReview;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
class DatabaseCardReview implements CardReview {
  private final CardRepository cards;
  private final Clock clock;
  private final CardImageStore images;

  DatabaseCardReview(CardRepository cards, Clock clock, CardImageStore images) {
    this.images = images;
    this.cards = cards;
    this.clock = clock;
  }

  @Override
  public Optional<Detail> inspect(long id) {
    return cards.findDetailByIdAndPublishAtLessThanEqual(
        id, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
  }

  @Override
  public Optional<Boolean> lock(long id) {
    return cards.lockHidden(id);
  }

  @Override
  public Optional<byte[]> photo(long id, int position) {
    return images.forReview(id, position);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<UUID> author(long id) {
    return cards.findAuthor(id);
  }

  @Override
  public void setHidden(long id, boolean hidden) {
    if (cards.setHidden(id, hidden) != 1) throw CardError.NOT_FOUND.exception();
  }
}
