package com.haroya.road.note;

import com.haroya.road.device.api.Suspensions;
import com.haroya.road.storage.api.PhotoIndex;
import com.haroya.road.storage.api.PhotoObjects;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Table;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
class S3CardImageStore implements CardImageStore, PhotoIndex {
  private final EntityManager em;
  private final PhotoObjects objects;

  private final Clock clock;
  private final Duration ttl;
  private final Suspensions suspensions;
  private final TransactionTemplate transaction;

  S3CardImageStore(
      EntityManager em,
      PhotoObjects objects,
      Clock clock,
      @Value("${note.image-url-ttl}") Duration ttl,
      Suspensions suspensions,
      PlatformTransactionManager manager) {
    transaction = new TransactionTemplate(manager);
    this.suspensions = suspensions;
    this.objects = objects;
    this.clock = clock;
    if (ttl.toSeconds() < 1 || ttl.compareTo(Duration.ofDays(7)) > 0)
      throw new IllegalArgumentException("note.image-url-ttl");
    this.ttl = ttl;
    this.em = em;
  }

  @Override
  @Transactional(propagation = Propagation.NEVER)
  public Uploaded put(long cardId, String role, int position, byte[] jpeg) {
    String key = newKey(cardId, role, position);
    objects.put(key, jpeg);
    return new Uploaded(cardId, role, position, key);
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void attach(List<Uploaded> photos) {
    for (var photo : photos) {
      em.persist(new StoredImage(photo.card(), photo.role(), photo.position(), photo.key()));
    }
    em.flush();
  }

  @Override
  public void discard(Uploaded photo) {
    objects.delete(photo.key());
  }

  private String newKey(long cardId, String role, int position) {
    return prefix() + cardId + "/" + UUID.randomUUID() + "/" + role + "-" + position + ".jpg";
  }

  private record PublicKey(String key, boolean published) {}

  @Override
  public Optional<URI> presign(long cardId, String role, int position) {
    return Optional.ofNullable(
            em.createQuery(
                    """
                select i.objectKey,i.published from StoredImage i join Card c on c.id=i.cardId
                where i.cardId=:id and i.role=:role and i.position=:position
                  and c.publishAt<=:now and c.moderationHidden=false and c.author not in :suspended
                  and (i.role<>'back' or (c.showPhotos=true and i.position>=0 and i.position<c.backPhotoCount))
                """,
                    PublicKey.class)
                .setParameter("id", cardId)
                .setParameter("role", role)
                .setParameter("position", position)
                .setParameter("suspended", suspensions.all())
                .setParameter("now", LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .getSingleResultOrNull())
        .flatMap(
            image ->
                image.published
                    ? Optional.of(image.key)
                    : Optional.ofNullable(
                        transaction.execute(status -> publish(cardId, role, position))))
        .map(key -> objects.presign(key, ttl));
  }

  private @Nullable String publish(long cardId, String role, int position) {
    var image =
        em.find(
            StoredImage.class,
            new StoredImage.Key(cardId, role, position),
            LockModeType.PESSIMISTIC_WRITE);
    if (image == null) return null;
    if (!image.published) {
      String uploaded = image.objectKey;
      image.objectKey = newKey(cardId, role, position);
      objects.copy(uploaded, image.objectKey);
      image.published = true;
      objects.deleteAfterCommit(List.of(uploaded));
    }
    return image.objectKey;
  }

  private record OwnedKey(long card, String role, int position, String key) {}

  @Override
  @Transactional(readOnly = true)
  public List<Photo> ownedBy(UUID author, Collection<Long> cards) {
    return em
        .createQuery(
            """
      select i.cardId,i.role,i.position,i.objectKey from StoredImage i join Card c on c.id=i.cardId
      where c.author=:author and i.cardId in :cards order by i.cardId,i.role,i.position
      """,
            OwnedKey.class)
        .setParameter("author", author)
        .setParameter("cards", cards)
        .getResultList()
        .stream()
        .map(p -> new Photo(p.card(), p.role(), p.position(), objects.presign(p.key(), ttl)))
        .toList();
  }

  @Override
  public Optional<byte[]> forReview(long cardId, int position) {
    if (position < 0) return Optional.empty();
    return Optional.ofNullable(
            em.createQuery(
                    """
      select i.objectKey from StoredImage i join Card c on c.id=i.cardId
      where c.id=:id and c.publishAt<=:now and i.role=:role and i.position=:position
        and (i.role='front' or (c.showPhotos=true and i.position<c.backPhotoCount))
      """,
                    String.class)
                .setParameter("id", cardId)
                .setParameter("now", LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .setParameter("role", position == 0 ? "front" : "back")
                .setParameter("position", position == 0 ? 0 : position - 1)
                .getSingleResultOrNull())
        .flatMap(objects::get);
  }

  @Override
  public String prefix() {
    return "cards/";
  }

  @Override
  public List<String> referenced(List<String> keys) {
    return em.createQuery(
            "select i.objectKey from StoredImage i where i.objectKey in :keys", String.class)
        .setParameter("keys", keys)
        .getResultList();
  }

  @Entity(name = "StoredImage")
  @Table(name = "card_images")
  @IdClass(StoredImage.Key.class)
  static class StoredImage {
    record Key(long cardId, String role, int position) {}

    @Id private long cardId;

    @Id
    @Column(length = 8)
    private String role;

    @Id private int position;

    @Column(nullable = false, length = 128)
    private String objectKey;

    @Column(nullable = false)
    private boolean published;

    protected StoredImage() {}

    StoredImage(long cardId, String role, int position, String objectKey) {
      this.cardId = cardId;
      this.role = role;
      this.position = position;
      this.objectKey = objectKey;
    }
  }
}
