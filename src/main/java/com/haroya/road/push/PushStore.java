package com.haroya.road.push;

import com.haroya.road.push.api.Notices.State;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class PushStore {
  private final EntityManager em;
  private final Clock clock;

  PushStore(EntityManager em, Clock clock) {
    this.em = em;
    this.clock = clock;
  }

  private LocalDateTime now() {
    return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
  }

  @Transactional
  public void register(String token, boolean sandbox, UUID device) {
    em.createQuery(
            """
      insert into PushDevice(token,sandbox,device,updatedAt) values(:token,:sandbox,:device,:now)
      on conflict(token) do update set sandbox=excluded.sandbox,device=excluded.device,updatedAt=excluded.updatedAt
      """)
        .setParameter("token", token)
        .setParameter("sandbox", sandbox)
        .setParameter("device", device)
        .setParameter("now", clock.instant())
        .executeUpdate();
  }

  @Transactional
  public void unregister(String token) {
    em.createQuery("delete from PushDevice where token=:token")
        .setParameter("token", token)
        .executeUpdate();
  }

  @Transactional(readOnly = true)
  public long devices() {
    return em.createQuery("select count(d) from PushDevice d", Long.class).getSingleResult();
  }

  @Transactional(readOnly = true)
  public List<PushDevice.Address> of(UUID device) {
    return em.createQuery(
            "select d.id,d.token,d.sandbox from PushDevice d where d.device=:device order by d.id",
            PushDevice.Address.class)
        .setParameter("device", device)
        .getResultList();
  }

  @Transactional
  public void create(PushNotice notice) {
    em.persist(notice);
  }

  LocalDateTime time() {
    return now();
  }

  @Transactional(readOnly = true)
  public List<PushNotice> recent() {
    return em.createQuery("from PushNotice n order by n.createdAt desc,n.id", PushNotice.class)
        .setMaxResults(20)
        .getResultList();
  }

  @Transactional(readOnly = true)
  public PushNotice find(UUID id) {
    return em.find(PushNotice.class, id.toString());
  }

  @Transactional
  public boolean start(UUID id) {
    return em.createQuery(
                """
      update PushNotice n set n.state=SENDING,n.startedAt=:now,
        n.maxId=coalesce((select max(d.id) from PushDevice d),0)
      where n.id=:id and n.state=DRAFT
      """)
            .setParameter("now", now())
            .setParameter("id", id.toString())
            .executeUpdate()
        == 1;
  }

  @Transactional(readOnly = true)
  public PushNotice sending() {
    return em.createQuery(
            "from PushNotice n where n.state=SENDING order by n.startedAt", PushNotice.class)
        .setMaxResults(1)
        .getSingleResultOrNull();
  }

  @Transactional(readOnly = true)
  public List<PushDevice.Address> next(long after, long max, int size) {
    return em.createQuery(
            "select d.id,d.token,d.sandbox from PushDevice d where d.id>:after and d.id<=:max order by d.id",
            PushDevice.Address.class)
        .setParameter("after", after)
        .setParameter("max", max)
        .setMaxResults(size)
        .getResultList();
  }

  @Transactional
  public void progress(String id, long last, int sent, int failed, List<Long> gone) {
    remove(gone);
    em.createQuery(
            """
      update PushNotice n set n.lastId=:last,n.sent=n.sent+:sent,n.failed=n.failed+:failed,
        n.removed=n.removed+:removed where n.id=:id
      """)
        .setParameter("last", last)
        .setParameter("sent", sent)
        .setParameter("failed", failed)
        .setParameter("removed", gone.size())
        .setParameter("id", id)
        .executeUpdate();
  }

  @Transactional
  public void remove(List<Long> ids) {
    if (!ids.isEmpty())
      em.createQuery("delete from PushDevice where id in :ids")
          .setParameter("ids", ids)
          .executeUpdate();
  }

  @Transactional
  public void finish(String id, State state) {
    em.createQuery("update PushNotice n set n.state=:state,n.finishedAt=:now where n.id=:id")
        .setParameter("state", state)
        .setParameter("now", now())
        .setParameter("id", id)
        .executeUpdate();
  }
}
