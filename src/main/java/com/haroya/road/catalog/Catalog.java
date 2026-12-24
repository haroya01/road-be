package com.haroya.road.catalog;

import com.haroya.road.catalog.api.CardCatalog;
import com.haroya.road.catalog.api.CatalogCard;
import com.haroya.road.storage.api.PhotoObjects;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Service
class Catalog implements CardCatalog {
  private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
  private static final Duration LINK = Duration.ofMinutes(5);
  private final EntityManager em;
  private final PhotoObjects objects;
  private final Clock clock;
  private final JsonMapper json;
  private final TransactionTemplate transaction;

  Catalog(
      EntityManager em,
      PhotoObjects objects,
      Clock clock,
      JsonMapper json,
      TransactionTemplate transaction) {
    this.em = em;
    this.objects = objects;
    this.clock = clock;
    this.json = json;
    this.transaction = transaction;
  }

  // The recorder's photos are swept by number, so a card's code keeps these out of that sweep.
  private static String folder(String code) {
    return "cards/catalog/" + code + "/";
  }

  private static String key(String code, String hash) {
    return folder(code) + hash + ".jpg";
  }

  private LocalDateTime now() {
    return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
  }

  private @Nullable CatalogCard card(@Nullable String text) {
    return text == null ? null : json.readValue(text, CatalogCard.class);
  }

  @Override
  @Transactional(readOnly = true)
  public List<Entry> entries() {
    return em
        .createQuery(
            "select c from CatalogEntry c order by c.changedAt desc,c.code", CatalogEntry.class)
        .getResultList()
        .stream()
        .map(c -> new Entry(card(c.draft), card(c.live), c.changedAt))
        .toList();
  }

  @Transactional(readOnly = true)
  List<String> live() {
    return em.createQuery(
            "select c.live from CatalogEntry c where c.live is not null order by c.code",
            String.class)
        .getResultList();
  }

  @Override
  public List<String> load(InputStream bundle) throws IOException {
    var cards =
        CatalogBundle.read(bundle, (code, hash, jpeg) -> objects.put(key(code, hash), jpeg));
    transaction.executeWithoutResult(status -> cards.forEach(this::draft));
    return cards.stream().map(CatalogCard::id).toList();
  }

  private void draft(CatalogCard card) {
    var entry = em.find(CatalogEntry.class, card.id(), LockModeType.PESSIMISTIC_WRITE);
    if (entry == null) {
      entry = new CatalogEntry(card.id(), now());
      em.persist(entry);
    }
    entry.draft = json.writeValueAsString(card);
    entry.changedAt = now();
  }

  private List<CatalogEntry> locked(List<String> codes) {
    if (codes.isEmpty()) return List.of();
    return em.createQuery(
            "select c from CatalogEntry c where c.code in :codes order by c.code",
            CatalogEntry.class)
        .setParameter("codes", codes)
        .setLockMode(LockModeType.PESSIMISTIC_WRITE)
        .getResultList();
  }

  @Override
  @Transactional
  public int publish(List<String> codes) {
    int changed = 0;
    for (var entry : locked(codes)) {
      if (entry.draft == null) continue;
      entry.live = entry.draft;
      entry.draft = null;
      entry.changedAt = now();
      changed++;
    }
    return changed;
  }

  @Override
  @Transactional
  public int withdraw(List<String> codes) {
    int changed = 0;
    for (var entry : locked(codes)) {
      if (entry.live == null) continue;
      if (entry.draft == null) entry.draft = entry.live;
      entry.live = null;
      entry.changedAt = now();
      changed++;
    }
    return changed;
  }

  @Override
  @Transactional
  public int discard(List<String> codes) {
    int changed = 0;
    var gone = new ArrayList<String>();
    for (var entry : locked(codes)) {
      if (entry.draft == null) continue;
      if (entry.live == null) {
        em.remove(entry);
        objects.list(folder(entry.code)).forEach(o -> gone.add(o.key()));
      } else {
        entry.draft = null;
        entry.changedAt = now();
      }
      changed++;
    }
    objects.deleteAfterCommit(gone);
    return changed;
  }

  @Override
  public Optional<byte[]> photo(String code, String hash) {
    return stored(code, hash, false).flatMap(objects::get);
  }

  Optional<URI> link(String code, String hash) {
    return stored(code, hash, true).map(key -> objects.presign(key, LINK));
  }

  private Optional<String> stored(String code, String hash, boolean open) {
    if (!HASH.matcher(hash).matches()) return Optional.empty();
    var entry = em.find(CatalogEntry.class, code);
    if (entry == null) return Optional.empty();
    boolean shown = holds(entry.live, hash) || (!open && holds(entry.draft, hash));
    return shown ? Optional.of(key(entry.code, hash)) : Optional.empty();
  }

  private boolean holds(@Nullable String text, String hash) {
    var card = card(text);
    return card != null && (hash.equals(card.picture()) || hash.equals(card.cover()));
  }
}
