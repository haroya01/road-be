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
    preserve("f.author=:id", id);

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

  public boolean erase(UUID author, long flag) {
    boolean owned =
        em.createQuery(
                    "select f.id from PeopleFlag f where f.id=:flag and f.author=:author and f.moderationHidden=false",
                    Long.class)
                .setParameter("flag", flag)
                .setParameter("author", author)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getSingleResultOrNull()
            != null;
    if (!owned) return false;
    preserve("f.id=:id", flag);
    em.createQuery("delete from FlagReceipt r where r.flag=:flag")
        .setParameter("flag", flag)
        .executeUpdate();
    em.createQuery("delete from FlagPhoto p where p.flag=:flag")
        .setParameter("flag", flag)
        .executeUpdate();
    em.createQuery("delete from PeopleFlag f where f.id=:flag")
        .setParameter("flag", flag)
        .executeUpdate();
    return true;
  }

  private void preserve(String owner, Object id) {
    var originals =
        em.createQuery(
                """
             select f.id,case when %1$s then concat(f.title,:newline,f.body) else f.title end,p.objectKey, %1$s
             from PeopleFlag f left join FlagPhoto p on p.flag=f.id
             where %2$s order by f.id
            """
                    .formatted(FlagReceipt.OPENED_REPORT, owner),
                Original.class)
            .setParameter("id", id)
            .setParameter("newline", "\n")
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getResultList();
    archive.preserve(Kind.FLAG, originals);
  }
}
