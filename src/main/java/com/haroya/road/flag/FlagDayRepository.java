package com.haroya.road.flag;

import com.haroya.road.flag.FlagHandout.Candidate;
import com.haroya.road.flag.FlagHandout.Recipient;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Repository;

@Repository
class FlagDayRepository {
  private final EntityManager em;

  FlagDayRepository(EntityManager em) {
    this.em = em;
  }

  Long lastDay(UUID viewer) {
    return em.createQuery("select d.lastDay from FlagDay d where d.viewer=:viewer", Long.class)
        .setParameter("viewer", viewer)
        .getSingleResultOrNull();
  }

  void insertDay(UUID viewer, long day) {
    em.persist(new FlagDay(viewer, day));
    em.flush();
  }

  boolean advance(UUID viewer, long day) {
    return em.createQuery(
                "update FlagDay d set d.lastDay=:day where d.viewer=:viewer and d.lastDay<:day")
            .setParameter("viewer", viewer)
            .setParameter("day", day)
            .executeUpdate()
        == 1;
  }

  boolean lockDay(UUID viewer, long day) {
    return em.createQuery(
                "select d.viewer from FlagDay d where d.viewer=:viewer and d.lastDay=:day",
                UUID.class)
            .setParameter("viewer", viewer)
            .setParameter("day", day)
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getSingleResultOrNull()
        != null;
  }

  private record Taken(FlagHandout.Slot slot, String station) {}

  Map<FlagHandout.Slot, String> taken(UUID viewer, long day) {
    return em
        .createQuery(
            """
      select r.slot,f.station from FlagReceipt r join PeopleFlag f on f.id=r.flag
      where r.viewer=:viewer and r.day=:day
      """,
            Taken.class)
        .setParameter("viewer", viewer)
        .setParameter("day", day)
        .getResultList()
        .stream()
        .collect(Collectors.toMap(Taken::slot, Taken::station));
  }

  private record Previous(long flag, String station, long expiresDay, Long openedDay) {}

  Recipient recipient(UUID viewer, long day, Set<UUID> blocked) {
    var received = new HashSet<Long>();
    var occupied = new HashSet<String>();
    var previous =
        em.createQuery(
                """
      select r.flag,f.station,r.expiresDay,r.openedDay from FlagReceipt r
      join PeopleFlag f on f.id=r.flag where r.viewer=:viewer
      union all select h.flag, null, 0L, null from FlagHide h where h.viewer=:viewer
      """,
                Previous.class)
            .setParameter("viewer", viewer)
            .getResultList();
    for (var row : previous) {
      received.add(row.flag);
      if (row.station != null && (row.openedDay != null || row.expiresDay > day))
        occupied.add(row.station);
    }
    return new Recipient(viewer, blocked, received, occupied);
  }

  List<Candidate> candidates(Recipient recipient) {
    var excluded = new HashSet<>(recipient.blockedAuthors());
    excluded.add(recipient.device());
    return em.createQuery(
            """
        select c.id,s.station,c.author
        from (select distinct p.station as station from PeopleFlag p) s
        join lateral (
          select f.id as id, f.author as author from PeopleFlag f
          where f.station=s.station and f.moderationHidden=false and f.author not in :excluded
            and f.id not in :received
          order by f.station desc, f.id desc limit 32
        ) c
        where s.station not in :occupied
        """,
            Candidate.class)
        .setParameter("excluded", excluded)
        .setParameter("received", recipient.receivedFlags())
        .setParameter("occupied", recipient.activeOrOpenedStations())
        .getResultList();
  }

  void save(UUID viewer, long day, long receivedAt, FlagHandout.Pick pick) {
    em.createQuery(
            """
            insert into FlagReceipt (viewer,flag,day,slot,receivedAt,expiresDay)
            select :viewer,f.id,:day,:slot,:receivedAt,:expiresDay
            from PeopleFlag f where f.id=:flag and f.moderationHidden=false
            """)
        .setParameter("viewer", viewer)
        .setParameter("flag", pick.flagId())
        .setParameter("day", day)
        .setParameter("slot", pick.slot())
        .setParameter("receivedAt", receivedAt)
        .setParameter("expiresDay", pick.expiresDay())
        .executeUpdate();
  }
}
