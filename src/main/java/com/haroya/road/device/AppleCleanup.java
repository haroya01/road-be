package com.haroya.road.device;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.api.AppleStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.util.List;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class AppleCleanup implements Runnable, AppleStatus {
  private final EntityManager em;
  private final Clock clock;
  private final TransactionTemplate tx;
  private final AppleClient client;
  private final AppleSigning signing;
  private String lastKey;

  AppleCleanup(
      EntityManager em,
      Clock clock,
      TransactionTemplate tx,
      AppleClient client,
      AppleSigning signing) {
    this.signing = signing;
    this.em = em;
    this.clock = clock;
    this.tx = tx;
    this.client = client;
  }

  @Override
  public State key() {
    return signing.state();
  }

  @Override
  @Transactional(readOnly = true)
  public long pending() {
    return em.createQuery("select count(*) from AppleRevocation", Long.class).getSingleResult();
  }

  @Override
  @Scheduled(fixedDelay = 30000, initialDelay = 30000)
  public void run() {
    var key = signing.current();
    boolean changed = key != null && !key.fingerprint.equals(lastKey);
    var due = tx.execute(status -> claim(clock.instant().getEpochSecond(), key != null, changed));
    lastKey = key == null ? null : key.fingerprint;
    for (var item : due) {
      try {
        client.revoke(item.ciphertext, key);
      } catch (ApiException retry) {
        continue;
      }
      tx.executeWithoutResult(
          status ->
              em.createQuery("delete from AppleRevocation where id=:id")
                  .setParameter("id", item.id)
                  .executeUpdate());
    }
  }

  private List<AppleRevocation> claim(long now, boolean enabled, boolean changed) {
    em.createQuery("delete from AppleReceipt where expiresAt<=:now")
        .setParameter("now", now)
        .executeUpdate();
    em.createQuery("delete from AppleIdentity where expiresAt<=:now")
        .setParameter("now", now)
        .executeUpdate();
    em.createQuery("delete from AppleRevocation where expiresAt<=:now")
        .setParameter("now", now)
        .executeUpdate();
    if (!enabled) return List.of();
    if (changed)
      em.createQuery("update AppleRevocation set retryAt=:now where retryAt>:now")
          .setParameter("now", now)
          .executeUpdate();
    var due =
        em.createQuery(
                "from AppleRevocation where retryAt<=:now order by retryAt,id",
                AppleRevocation.class)
            .setParameter("now", now)
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .setMaxResults(5)
            .getResultList();
    for (var item : due) item.retryAt = now + 300;
    return due;
  }
}
