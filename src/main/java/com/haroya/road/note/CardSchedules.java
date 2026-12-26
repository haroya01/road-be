package com.haroya.road.note;

import com.haroya.road.device.api.DeviceLifecycle;
import com.haroya.road.note.CardImageStore.Uploaded;
import com.haroya.road.note.api.CardErasure;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Service
class CardSchedules {
  private final CardRepository cards;
  private final CardImageStore images;
  private final TransactionTemplate transaction;
  private final JsonMapper json;
  private final DeviceLifecycle lifecycle;
  private final CardErasure erasure;

  CardSchedules(
      CardErasure erasure,
      DeviceLifecycle lifecycle,
      CardRepository cards,
      CardImageStore images,
      TransactionTemplate transaction,
      JsonMapper json) {
    this.erasure = erasure;
    this.lifecycle = lifecycle;
    this.cards = cards;
    this.images = images;
    this.transaction = transaction;
    this.json = json;
  }

  @Transactional(readOnly = true)
  List<Card.Receipt> mine(UUID author, Instant now) {
    return cards.findByAuthorOrderByPublishAtDescIdDesc(author).stream()
        .map(card -> card.receipt(now))
        .toList();
  }

  @Transactional
  void withdraw(UUID author, long id) {
    lifecycle.requireActive(author);
    var card = cards.findByIdAndAuthor(id, author).orElseThrow(CardError.NOT_FOUND::exception);
    erasure.preserve(author, id);
    cards.delete(card);
  }

  Card.Receipt schedule(UUID author, CardUpload upload, Clock received) {
    var meta = upload.meta;
    Instant now = received.instant();
    byte[] requestHash = upload.requestHash(author);
    byte[] fingerprint = upload.fingerprint(json);
    if (!meta.kind().equals("station") && !meta.requested().isAfter(now)) {
      return replay(author, requestHash, fingerprint, now);
    }
    Instant publishAt;
    try {
      publishAt = meta.publishAt(received, ThreadLocalRandom.current());
    } catch (IllegalArgumentException e) {
      throw CardError.INVALID.exception();
    }
    var previous = cards.findByAuthorAndRequestHash(author, requestHash);
    if (previous.isPresent()) return replay(previous.get(), fingerprint, now);

    var card = new Card(author, upload, requestHash, fingerprint, publishAt);
    var unattached = new ArrayList<Uploaded>();
    try {
      unattached.add(images.put(card.id(), "front", 0, upload.image));
      unattached.add(images.put(card.id(), "thumb", 0, upload.thumb));
      for (int i = 0; i < upload.backPhotos.size(); i++)
        unattached.add(images.put(card.id(), "back", i, upload.backPhotos.get(i)));

      return transaction.execute(
          status -> {
            lifecycle.requireActive(author);
            cards.saveAndFlush(card);
            images.attach(unattached);
            unattached.clear();
            return card.receipt(now);
          });
    } catch (DataIntegrityViolationException e) {
      if (!(e.getCause() instanceof ConstraintViolationException violation)
          || violation.getErrorCode() != 1062
          || !"cards.cards_request".equals(violation.getConstraintName())) throw e;
      return replay(author, requestHash, fingerprint, now);
    } finally {
      unattached.forEach(images::discard);
    }
  }

  private Card.Receipt replay(UUID author, byte[] requestHash, byte[] fingerprint, Instant now) {
    var card =
        cards
            .findByAuthorAndRequestHash(author, requestHash)
            .orElseThrow(CardError.INVALID::exception);
    return replay(card, fingerprint, now);
  }

  private static Card.Receipt replay(Card card, byte[] fingerprint, Instant now) {
    if (!card.matches(fingerprint)) throw CardError.CONFLICT.exception();
    return card.receipt(now);
  }
}
