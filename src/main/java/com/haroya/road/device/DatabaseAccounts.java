package com.haroya.road.device;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.api.Accounts;
import com.haroya.road.device.api.Suspensions;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
class DatabaseAccounts implements Accounts, Suspensions, SmartInitializingSingleton {
  private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
  private static final String ACCOUNT =
      """
      select d.id,d.nickname,d.mark,d.createdAt,d.moderationHidden,s.reason,s.createdAt
      from Device d left join Suspension s on s.device=d.id
      """;
  private final EntityManager em;
  private final Clock clock;
  private volatile Set<UUID> current = Set.of();

  DatabaseAccounts(EntityManager em, Clock clock) {
    this.em = em;
    this.clock = clock;
  }

  @Override
  public void afterSingletonsInstantiated() {
    current =
        Set.copyOf(em.createQuery("select s.device from Suspension s", UUID.class).getResultList());
  }

  @Override
  public Set<UUID> all() {
    return current;
  }

  private Optional<Account> one(String condition, Object value) {
    return Optional.ofNullable(
        em.createQuery(ACCOUNT + " where " + condition, Account.class)
            .setParameter("value", value)
            .getSingleResultOrNull());
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<Account> find(UUID id) {
    return one("d.id=:value", id);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<Account> named(String nickname) {
    try {
      return one("d.nicknameKey=:value", new Nickname(nickname).key());
    } catch (ApiException invalid) {
      return Optional.empty();
    }
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<Account> marked(String mark) {
    return one("d.mark=:value", mark);
  }

  @Override
  @Transactional(readOnly = true)
  public List<Account> suspended() {
    return em.createQuery(
            ACCOUNT + " where s.device is not null order by s.createdAt desc,d.id", Account.class)
        .setMaxResults(50)
        .getResultList();
  }

  @Override
  @Transactional(readOnly = true)
  public List<Account> recent() {
    return em.createQuery(ACCOUNT + " order by d.createdAt desc,d.id", Account.class)
        .setMaxResults(20)
        .getResultList();
  }

  private boolean lock(UUID id) {
    return em.createQuery("select d.id from Device d where d.id=:id", UUID.class)
            .setParameter("id", id)
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getSingleResultOrNull()
        != null;
  }

  @Override
  @Transactional
  public boolean suspend(UUID id, Reason reason) {
    if (!lock(id) || em.find(Suspension.class, id) != null) return false;
    var now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    em.persist(new Suspension(id, reason, now));
    em.createQuery(
            """
      insert into AppleBan(subjectHash,createdAt)
      select a.subjectHash,:now from AppleIdentity a where a.device=:id
        and not exists (select 1 from AppleBan b where b.subjectHash=a.subjectHash)
      """)
        .setParameter("now", now)
        .setParameter("id", id)
        .executeUpdate();
    afterCommit(id, true);
    return true;
  }

  @Override
  @Transactional
  public boolean lift(UUID id) {
    if (!lock(id)) return false;
    em.createQuery(
            """
      delete from AppleBan b where b.subjectHash in
        (select a.subjectHash from AppleIdentity a where a.device=:id)
      """)
        .setParameter("id", id)
        .executeUpdate();
    boolean lifted =
        em.createQuery("delete from Suspension where device=:id")
                .setParameter("id", id)
                .executeUpdate()
            == 1;
    afterCommit(id, false);
    return lifted;
  }

  private void afterCommit(UUID id, boolean suspended) {
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            update(id, suspended);
          }
        });
  }

  private synchronized void update(UUID id, boolean suspended) {
    var next = new HashSet<>(current);
    if (suspended) next.add(id);
    else next.remove(id);
    current = Set.copyOf(next);
  }

  @Override
  @Transactional(readOnly = true)
  public List<Day> signups(int days) {
    var today = clock.instant().atZone(TOKYO).toLocalDate();
    var first = today.minusDays(days - 1L);
    var counts =
        em
            .createQuery(
                """
      select cast(d.createdAt + 9 hour as LocalDate),count(d) from Device d
      where d.createdAt>=:start group by cast(d.createdAt + 9 hour as LocalDate)
      """,
                Day.class)
            .setParameter(
                "start",
                LocalDateTime.ofInstant(first.atStartOfDay(TOKYO).toInstant(), ZoneOffset.UTC))
            .getResultList()
            .stream()
            .collect(Collectors.toMap(Day::date, Day::count));
    return IntStream.range(0, days)
        .mapToObj(today::minusDays)
        .map(date -> new Day(date, counts.getOrDefault(date, 0L)))
        .toList();
  }
}
