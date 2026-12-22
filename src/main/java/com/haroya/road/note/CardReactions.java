package com.haroya.road.note;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.DeviceLifecycle;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.BlockList;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.moderation.api.ReportQuery;
import com.haroya.road.note.api.CardReview;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
class CardReactions {
  private static final Set<String> REASONS = Set.of("spam", "abuse", "personal", "other");
  private final CardRepository cards;
  private final BlockList blocks;
  private final ReportQuery reports;
  private final ReportIntake intake;
  private final CardReview review;
  private final EntityManager em;
  private final Clock clock;
  private final DeviceLifecycle lifecycle;

  CardReactions(
      DeviceLifecycle lifecycle,
      CardRepository cards,
      BlockList blocks,
      ReportQuery reports,
      ReportIntake intake,
      CardReview review,
      EntityManager em,
      Clock clock) {
    this.lifecycle = lifecycle;
    this.cards = cards;
    this.blocks = blocks;
    this.reports = reports;
    this.intake = intake;
    this.review = review;
    this.em = em;
    this.clock = clock;
  }

  void setLiked(CurrentDevice device, long id, boolean liked) {
    var viewer = lockVisible(device, id, CardError.INVALID);
    if (reports.reportedBy(viewer, Kind.CARD).contains(Long.toString(id)))
      throw CardError.NOT_FOUND.exception();
    if (liked) {
      if (em.find(CardLike.class, new CardLike.Pair(id, device.id())) == null)
        em.persist(new CardLike(id, device.id()));
    } else {
      em.createQuery("delete from CardLike where cardId=:id and deviceId=:device")
          .setParameter("id", id)
          .setParameter("device", device.id())
          .executeUpdate();
    }
  }

  void report(CurrentDevice device, long id, String reason) {
    if (!REASONS.contains(reason)) throw CardError.REPORT_REASON.exception();
    lockVisible(device, id, CardError.REPORT_TARGET);
    if (intake.accept(device.id(), Kind.CARD, Long.toString(id), reason, null))
      review.setHidden(id, true);
  }

  private Viewer lockVisible(CurrentDevice device, long id, CardError self) {
    var now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    lifecycle.requireActive(device.id());
    var author = cards.lockPublishedAuthor(id, now).orElseThrow(CardError.NOT_FOUND::exception);
    if (author.equals(device.id())) throw self.exception();
    var viewer = new Viewer(device.id(), device.mark());
    if (blocks.hiddenBy(viewer).contains(author)) throw CardError.NOT_FOUND.exception();
    return viewer;
  }
}
