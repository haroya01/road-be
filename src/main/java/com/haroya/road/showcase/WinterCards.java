package com.haroya.road.showcase;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.api.DeviceLifecycle;
import com.haroya.road.record.api.PublicRecords;
import com.haroya.road.record.api.RecordWithdrawn;
import com.haroya.road.showcase.CardCollection.Standings;
import com.haroya.road.showcase.WinterEvent.Action;
import com.haroya.road.showcase.api.PublicCards;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class WinterCards implements PublicCards {
  private final EntityManager em;
  private final Clock clock;
  private final PublicRecords records;
  private final DeviceLifecycle lifecycle;

  WinterCards(DeviceLifecycle lifecycle, EntityManager em, Clock clock, PublicRecords records) {
    this.lifecycle = lifecycle;
    this.em = em;
    this.clock = clock;
    this.records = records;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  CardCollection get(UUID device) {
    var now = clock.instant();
    return collection(em.find(WinterEntry.class, key(device)), now);
  }

  @Override
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Optional<Cover> forDevice(UUID device) {
    var entry = em.find(WinterEntry.class, key(device));
    if (entry == null || !entry.winterPublic()) return Optional.empty();
    var cards = collection(entry, clock.instant());
    return Optional.of(new Cover(cards.stations(), cards.featured(), cards.winter()));
  }

  @EventListener
  @Transactional(propagation = Propagation.MANDATORY)
  void withdraw(RecordWithdrawn event) {
    em.createQuery(
            """
            update WinterEntry e set e.winterPublic = false, e.featured = false
            where e.device = :device and e.winterPublic = true
            """)
        .setParameter("device", event.device())
        .executeUpdate();
  }

  @Transactional
  CardCollection update(UUID device, WinterEvent.Update update) {
    var action = update.action();
    if ((action == Action.PUBLISH || action == Action.FEATURE) && !records.lockForWrite(device)) {
      throw new ApiException(HttpStatus.FORBIDDEN, "record_private");
    }
    var entry =
        action == Action.JOIN
            ? join(device, update.count())
            : em.find(WinterEntry.class, key(device), LockModeType.PESSIMISTIC_WRITE);
    var now = clock.instant();
    switch (action) {
      case JOIN, SYNC -> {
        WinterEvent.requireOpen(now);
        var participant = participant(entry);
        if (action == Action.JOIN || update.count() > participant.stations())
          participant.sync(update.count());
      }
      case PUBLISH -> participant(entry).publish(update.count());
      case FEATURE -> participant(entry).feature();
      case LEAVE -> {
        if (entry != null) entry.leave();
      }
      case HIDE -> {
        if (entry != null) entry.hide();
      }
    }
    return collection(entry, now);
  }

  private static WinterEntry participant(WinterEntry entry) {
    if (entry == null || !entry.participating()) {
      throw ApiException.badRequest("not_participating");
    }
    return entry;
  }

  private static WinterEntry.Key key(UUID device) {
    return new WinterEntry.Key(device, WinterEvent.ID, WinterEvent.VERSION);
  }

  private WinterEntry join(UUID device, int count) {
    WinterEvent.requireOpen(clock.instant());
    lifecycle.requireActive(device);
    em.createQuery(
            """
            insert into WinterEntry (device,eventId,version,stations,participating)
            values (:device,:event,:version,:count,true)
            on conflict do update set participating=true
            """)
        .setParameter("device", device)
        .setParameter("event", WinterEvent.ID)
        .setParameter("version", WinterEvent.VERSION)
        .setParameter("count", count)
        .executeUpdate();
    return em.find(WinterEntry.class, key(device));
  }

  private CardCollection collection(WinterEntry entry, Instant now) {
    if (entry == null) return CardCollection.empty();
    var standings = entry.participating() ? standings(entry.stations()) : null;
    return CardCollection.of(entry, standings, WinterEvent.finalized(now));
  }

  private Standings standings(int stations) {
    return em.createQuery(
            """
            select count(*), count(case when stations > :stations then 1 end)
            from WinterEntry
            where eventId = :event and version = :version and participating = true
            """,
            Standings.class)
        .setParameter("stations", stations)
        .setParameter("event", WinterEvent.ID)
        .setParameter("version", WinterEvent.VERSION)
        .getSingleResult();
  }
}
