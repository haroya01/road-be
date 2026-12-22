package com.haroya.road.community.api;

import com.haroya.road.moderation.api.EvidenceArchive;
import com.haroya.road.moderation.api.EvidenceArchive.Original;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class PostErasure {
  private final EntityManager em;
  private final EvidenceArchive archive;

  PostErasure(EntityManager em, EvidenceArchive archive) {
    this.em = em;
    this.archive = archive;
  }

  public void preserveThread(long id) {
    var originals =
        em.createQuery(
                """
      select n.id,n.body,cast(null as String) from CommunityPost n
      where n.id=:id or n.parentId=:id order by n.id
      """,
                Original.class)
            .setParameter("id", id)
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getResultList();
    archive.preserve(Kind.COMMUNITY, originals);
  }

  public int expire(Instant before) {
    var roots =
        em.createQuery(
                "select n.id from CommunityPost n where n.parentId is null and n.expiresAt<=:before order by n.expiresAt,n.id",
                Long.class)
            .setParameter("before", before)
            .setMaxResults(200)
            .getResultList();
    if (roots.isEmpty()) return 0;
    var originals =
        em.createQuery(
                "select n.id,n.body,cast(null as String) from CommunityPost n where n.id in :roots or n.parentId in :roots order by n.id",
                Original.class)
            .setParameter("roots", roots)
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getResultList();
    archive.preserve(Kind.COMMUNITY, originals);
    em.createQuery("delete from CommunityPost where parentId in :roots")
        .setParameter("roots", roots)
        .executeUpdate();
    em.createQuery("delete from CommunityPost where id in :roots")
        .setParameter("roots", roots)
        .executeUpdate();
    return roots.size();
  }

  public void erase(UUID id) {
    var originals =
        em.createQuery(
                "select n.id,n.body,cast(null as String) from CommunityPost n where n.deviceId=:id and n.parentId is null order by n.id",
                Original.class)
            .setParameter("id", id)
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getResultList();
    var replies =
        em.createQuery(
                "select n.id,n.body,cast(null as String) from CommunityPost n where n.parentId is not null and (n.deviceId=:id or n.parentId in :roots) order by n.id",
                Original.class)
            .setParameter("id", id)
            .setParameter("roots", originals.stream().map(Original::id).toList())
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getResultList();
    originals.addAll(replies);
    archive.preserve(Kind.COMMUNITY, originals);

    em.createQuery("delete from CommunityBlock where blocker=:id or blocked=:id")
        .setParameter("id", id)
        .executeUpdate();
    em.createQuery("delete from PostAgreement where deviceId=:id")
        .setParameter("id", id)
        .executeUpdate();
    em.createQuery("delete from OfficialAgreement where deviceId=:id")
        .setParameter("id", id)
        .executeUpdate();
    em.createQuery("delete from CommunityPost where deviceId=:id")
        .setParameter("id", id)
        .executeUpdate();
  }
}
