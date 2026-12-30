package com.haroya.road.moderation;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
class BlockRepository {
  private final EntityManager em;

  BlockRepository(EntityManager em) {
    this.em = em;
  }

  boolean exists(UUID blocker, UUID blocked) {
    return !em.createQuery(
            "select b.blocked from Block b where b.blocker = :blocker and b.blocked = :blocked",
            UUID.class)
        .setParameter("blocker", blocker)
        .setParameter("blocked", blocked)
        .getResultList()
        .isEmpty();
  }

  boolean existsEitherWay(UUID first, UUID second) {
    return !em.createQuery(
            """
            select b.blocked from Block b
            where (b.blocker = :first and b.blocked = :second)
               or (b.blocker = :second and b.blocked = :first)
            """,
            UUID.class)
        .setParameter("first", first)
        .setParameter("second", second)
        .getResultList()
        .isEmpty();
  }

  void insert(Block block) {
    em.persist(block);
    em.flush();
  }

  void unblock(UUID blocker, UUID blocked) {
    em.createQuery("delete from Block b where b.blocker = :blocker and b.blocked = :blocked")
        .setParameter("blocker", blocker)
        .setParameter("blocked", blocked)
        .executeUpdate();
  }

  List<BlockCursor> page(UUID blocker, BlockCursor after, int limit) {
    String seek =
        after == null
            ? ""
            : " and (b.createdAt < :time or (b.createdAt = :time and b.blocked < :blocked))";
    var query =
        em.createQuery(
                "select b.createdAt, b.blocked from Block b where b.blocker = :blocker"
                    + seek
                    + " order by b.createdAt desc, b.blocked desc",
                BlockCursor.class)
            .setParameter("blocker", blocker)
            .setMaxResults(limit);
    if (after != null) {
      query.setParameter("time", after.createdAt()).setParameter("blocked", after.blocked());
    }
    return query.getResultList();
  }

  Set<UUID> hiddenBy(UUID blocker) {
    return Set.copyOf(
        em.createQuery("select b.blocked from Block b where b.blocker = :blocker", UUID.class)
            .setParameter("blocker", blocker)
            .getResultList());
  }

  Set<UUID> eitherWay(UUID viewer) {
    return Set.copyOf(
        em.createQuery(
                """
        select b.blocked from Block b where b.blocker=:viewer
        union all select b.blocker from Block b where b.blocked=:viewer
        """,
                UUID.class)
            .setParameter("viewer", viewer)
            .getResultList());
  }
}
