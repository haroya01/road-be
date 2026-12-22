package com.haroya.road.moderation;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.DeviceLifecycle;
import com.haroya.road.device.api.ProfileReview;
import com.haroya.road.moderation.api.ReportIntake;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class ProfileReports {
  private static final Set<String> REASONS = Set.of("spam", "abuse", "personal", "other");

  private final ProfileReview devices;
  private final ReportIntake intake;
  private final DeviceLifecycle lifecycle;

  ProfileReports(DeviceLifecycle lifecycle, ProfileReview devices, ReportIntake intake) {
    this.lifecycle = lifecycle;
    this.devices = devices;
    this.intake = intake;
  }

  @Transactional(isolation = Isolation.READ_COMMITTED)
  void submit(CurrentDevice reporter, String mark, String reason, String note) {
    if (reason == null || !REASONS.contains(reason)) {
      throw ModerationError.REASON.badRequest();
    }
    if (lifecycle.lockProfileForReport(reporter, mark).isEmpty())
      throw ModerationError.TARGET.badRequest();
    if (intake.accept(reporter.id(), ReportIntake.Kind.PROFILE, mark, reason, note))
      devices.setHidden(mark, true);
  }
}
