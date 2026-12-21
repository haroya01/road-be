package com.haroya.road.moderation;

import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.moderation.api.TextPolicy;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class DatabaseReportIntake implements ReportIntake {
  private final ReportRepository reports;
  private final Clock clock;

  DatabaseReportIntake(ReportRepository reports, Clock clock) {
    this.reports = reports;
    this.clock = clock;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void accept(UUID reporter, Kind kind, String target, String reason, String note) {
    String text =
        TextPolicy.MULTILINE_LF
            .normalize(note == null ? "" : note, Report.MAX_NOTE_GRAPHEMES)
            .orElseThrow(ModerationError.NOTE::badRequest);
    String type = kind.name().toLowerCase(Locale.ROOT);
    if (reports.existsByReporterAndKindAndTarget(reporter, type, target)) return;
    var now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    reports.saveAndFlush(
        new Report(reporter, type, target, reason, text.isEmpty() ? null : text, now));
  }
}
