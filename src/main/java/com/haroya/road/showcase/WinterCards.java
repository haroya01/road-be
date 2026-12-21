package com.haroya.road.showcase;

import com.haroya.road.common.ApiException;
import com.haroya.road.showcase.CardCollection.Standings;
import com.haroya.road.showcase.WinterEvent.Action;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class WinterCards {
  private final EntityManager em;
  private final Clock clock;

  WinterCards(EntityManager em, Clock clock) {
    this.em = em;
    this.clock = clock;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  CardCollection get(UUID device) {
    var now = clock.instant();
    return collection(em.find(WinterEntry.class, key(device)), now);
  }

  @Transactional
  CardCollection update(UUID device, WinterEvent.Update update) {
    if (update.action() == Action.JOIN) {
      WinterEvent.requireOpen(clock.instant());
      join(device, update.count());
      var now = clock.instant();
      WinterEvent.requireOpen(now);
      return collection(em.find(WinterEntry.class, key(device)), now);
    }

    var entry = em.find(WinterEntry.class, key(device), LockModeType.PESSIMISTIC_WRITE);
    var now = clock.instant();
    if (update.action() == Action.LEAVE) {
      if (entry != null) entry.leave();
    } else {
      WinterEvent.requireOpen(now);
      if (entry == null || !entry.participating()) {
        throw ApiException.badRequest("not_participating");
      }
      entry.sync(update.count());
    }
    return collection(entry, now);
  }

  private static WinterEntry.Key key(UUID device) {
    return new WinterEntry.Key(device, WinterEvent.ID, WinterEvent.VERSION);
  }

  private void join(UUID device, int count) {
    em.createQuery(
            """
            insert into WinterEntry (device,eventId,version,stations,participating)
            values (:device,:event,:version,:count,true)
            on conflict do update set stations=excluded.stations, participating=true
            """)
        .setParameter("device", device)
        .setParameter("event", WinterEvent.ID)
        .setParameter("version", WinterEvent.VERSION)
        .setParameter("count", count)
        .executeUpdate();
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
