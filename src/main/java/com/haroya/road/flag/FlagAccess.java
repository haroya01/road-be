package com.haroya.road.flag;

import com.haroya.road.device.api.Viewer;
import com.haroya.road.flag.api.FlagReview;
import com.haroya.road.moderation.api.BlockList;
import com.haroya.road.moderation.api.ReportIntake;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class FlagAccess {
  private final FlagPhotoStore photos;
  private final BlockList blocks;
  private final FlagReceiptRepository receipts;
  private final ReportIntake reports;
  private final FlagReview review;

  FlagAccess(
      FlagPhotoStore photos,
      BlockList blocks,
      FlagReceiptRepository receipts,
      ReportIntake reports,
      FlagReview review) {
    this.review = review;
    this.photos = photos;
    this.blocks = blocks;
    this.receipts = receipts;
    this.reports = reports;
  }

  @Transactional(readOnly = true)
  byte[] photo(Viewer viewer, long flag) {
    return photos
        .visibleTo(flag, viewer.id(), blocks.hiddenBy(viewer))
        .orElseThrow(FlagError.NOT_FOUND::exception);
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  void hide(UUID viewer, long flag, boolean report, String note) {
    if (report && review.lock(flag).isEmpty()) throw FlagError.NOT_FOUND.exception();
    var receipt = receipts.lock(viewer, flag).orElseThrow(FlagError.NOT_FOUND::exception);
    if (report && receipt.reportedOpened() == null) {
      receipts.report(viewer, flag, receipt.openedDay() != null);
    } else if (!receipt.hidden()) {
      receipts.hide(viewer, flag);
    }
    if (report && reports.accept(viewer, ReportIntake.Kind.FLAG, Long.toString(flag), null, note))
      review.setHidden(flag, true);
  }
}
