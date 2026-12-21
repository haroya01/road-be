package com.haroya.road.flag;

import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.BlockList;
import com.haroya.road.moderation.api.ReportIntake;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class FlagAccess {
  private final FlagPhotoStore photos;
  private final BlockList blocks;
  private final FlagReceiptRepository receipts;
  private final ReportIntake reports;

  FlagAccess(
      FlagPhotoStore photos,
      BlockList blocks,
      FlagReceiptRepository receipts,
      ReportIntake reports) {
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

  @Transactional
  void hide(UUID viewer, long flag, boolean report, String note) {
    boolean hidden = receipts.lockHidden(viewer, flag).orElseThrow(FlagError.NOT_FOUND::exception);
    if (!hidden) receipts.hide(viewer, flag);
    if (report) reports.accept(viewer, ReportIntake.Kind.FLAG, Long.toString(flag), null, note);
  }
}
