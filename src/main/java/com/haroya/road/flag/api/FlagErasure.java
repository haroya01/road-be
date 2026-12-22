package com.haroya.road.flag.api;

import com.haroya.road.flag.FlagReceipt;
import com.haroya.road.moderation.api.EvidenceArchive;
import com.haroya.road.moderation.api.EvidenceArchive.Original;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class FlagErasure {
  private final EntityManager em;
  private final EvidenceArchive archive;

  FlagErasure(EntityManager em, EvidenceArchive archive) {
    this.em = em;
    this.archive = archive;
  }

  public void erase(UUID id) {
    var originals =
        em.createQuery(
                """
             select f.id,case when %1$s then concat(f.title,:newline,f.body) else f.title end,p.objectKey, %1$s
             from PeopleFlag f left join FlagPhoto p on p.flag=f.id
             where f.author=:id order by f.id
            """
                    .formatted(FlagReceipt.OPENED_REPORT),
                Original.class)
            .setParameter("id", id)
            .setParameter("newline", "\n")
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getResultList();
    archive.preserve(Kind.FLAG, originals);

    em.createQuery(
            "delete from FlagReceipt where viewer=:id or flag in (select id from PeopleFlag where author=:id)")
        .setParameter("id", id)
        .executeUpdate();
    em.createQuery("delete from FlagDay where viewer=:id").setParameter("id", id).executeUpdate();
    em.createQuery(
            "delete from FlagPhoto where flag in (select id from PeopleFlag where author=:id)")
        .setParameter("id", id)
        .executeUpdate();
    em.createQuery("delete from PeopleFlag where author=:id")
        .setParameter("id", id)
        .executeUpdate();
  }
}
