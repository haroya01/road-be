package com.haroya.road.flag;

import com.haroya.road.device.api.DeviceLifecycle;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.flag.api.FlagErasure;
import com.haroya.road.flag.api.FlagReview;
import com.haroya.road.moderation.api.BlockList;
import com.haroya.road.moderation.api.ReportIntake;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class FlagAccess {
  private final EntityManager em;
  private final FlagPhotoStore photos;
  private final BlockList blocks;
  private final FlagReceiptRepository receipts;
  private final ReportIntake reports;
  private final FlagReview review;
  private final DeviceLifecycle lifecycle;
  private final FlagErasure erasure;

  FlagAccess(
      EntityManager em,
      DeviceLifecycle lifecycle,
      FlagPhotoStore photos,
      BlockList blocks,
      FlagReceiptRepository receipts,
      ReportIntake reports,
      FlagReview review,
      FlagErasure erasure) {
    this.em = em;
    this.erasure = erasure;
    this.lifecycle = lifecycle;
    this.review = review;
    this.photos = photos;
    this.blocks = blocks;
    this.receipts = receipts;
    this.reports = reports;
  }

  @Transactional(readOnly = true)
  byte[] photo(Viewer viewer, long flag) {
    return photos
        .visibleTo(flag, viewer.id(), blocks.hiddenEitherWay(viewer))
        .orElseThrow(FlagError.NOT_FOUND::exception);
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  void hide(Viewer actor, long flag, boolean report, String note) {
    UUID viewer = actor.id();
    boolean received = receipts.received(viewer, flag);
    if (received) lifecycle.requireActive(viewer);
    else lifecycle.lockActive(viewer);
    boolean hidden =
        (report || !received) && review.lock(flag).orElseThrow(FlagError.NOT_FOUND::exception);
    var receipt = receipts.lock(viewer, flag).orElse(null);
    if (receipt == null) {
      if (received) throw FlagError.NOT_FOUND.exception();
      hideNotebook(actor, flag, report, hidden);
    } else if (report && receipt.reportedOpened() == null) {
      receipts.report(viewer, flag, receipt.openedDay() != null);
    } else if (!receipt.hidden()) {
      receipts.hide(viewer, flag);
    }
    if (report && reports.accept(viewer, ReportIntake.Kind.FLAG, Long.toString(flag), null, note))
      review.setHidden(flag, true);
  }

  private void hideNotebook(Viewer actor, long flag, boolean report, boolean hidden) {
    UUID viewer = actor.id();
    var author = review.author(flag).orElseThrow(FlagError.NOT_FOUND::exception);
    if (author.equals(viewer) || blocks.hiddenEitherWay(actor).contains(author))
      throw FlagError.NOT_FOUND.exception();
    var previous = em.find(FlagHide.class, new FlagHide.Key(viewer, flag));
    if (previous == null) {
      if (hidden) throw FlagError.NOT_FOUND.exception();
      em.persist(new FlagHide(viewer, flag, report));
    } else if (report) previous.report();
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  void delete(UUID author, long flag) {
    lifecycle.requireActive(author);
    if (!erasure.erase(author, flag)) throw FlagError.NOT_FOUND.exception();
  }
}
