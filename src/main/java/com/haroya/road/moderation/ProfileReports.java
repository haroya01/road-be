package com.haroya.road.moderation;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.DeviceDirectory;
import com.haroya.road.moderation.api.ReportIntake;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ProfileReports {
  private static final Set<String> REASONS = Set.of("spam", "abuse", "personal", "other");

  private final DeviceDirectory devices;
  private final ReportIntake intake;

  ProfileReports(DeviceDirectory devices, ReportIntake intake) {
    this.devices = devices;
    this.intake = intake;
  }

  @Transactional
  void submit(CurrentDevice reporter, String mark, String reason, String note) {
    if (reason == null || !REASONS.contains(reason)) {
      throw ModerationError.REASON.badRequest();
    }
    var target =
        devices
            .byMark(mark)
            .filter(author -> author.mark().equals(mark) && !author.id().equals(reporter.id()))
            .orElseThrow(ModerationError.TARGET::badRequest);
    intake.accept(reporter.id(), ReportIntake.Kind.PROFILE, target.mark(), reason, note);
  }
}
