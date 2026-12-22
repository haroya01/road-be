package com.haroya.road.note.api;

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
public class CardErasure {
  private final EntityManager em;
  private final EvidenceArchive archive;

  CardErasure(EntityManager em, EvidenceArchive archive) {
    this.em = em;
    this.archive = archive;
  }

  public void preserve(UUID id, Long card) {
    var originals =
        em.createQuery(
                """
             select c.id,concat(c.setLabel,coalesce(concat(:newline,c.message),'')),i.objectKey, case when i.role='front' or (i.role='back' and c.showPhotos=true and i.position>=0 and i.position<c.backPhotoCount) then true else false end
             from Card c left join StoredImage i on i.cardId=c.id
             where c.author=:id and (:card is null or c.id=:card)
             order by c.id,case i.role when 'front' then 0 when 'back' then 1 else 2 end,i.position
            """,
                Original.class)
            .setParameter("id", id)
            .setParameter("card", card)
            .setParameter("newline", "\n")
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getResultList();
    archive.preserve(Kind.CARD, originals);
  }

  public void erase(UUID id) {
    preserve(id, null);

    em.createQuery("delete from CardLike where deviceId=:id")
        .setParameter("id", id)
        .executeUpdate();
    em.createQuery("delete from Card where author=:id").setParameter("id", id).executeUpdate();
  }
}
