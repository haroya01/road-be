package com.haroya.road.moderation;

import com.haroya.road.device.api.ProfileReview;
import com.haroya.road.moderation.api.ReportIntake;
import com.haroya.road.moderation.api.TextPolicy;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class DatabaseReportIntake implements ReportIntake {
  private final ProfileReview profiles;
  private final ReportRepository reports;
  private final Clock clock;
  private final EntityManager em;

  DatabaseReportIntake(
      ReportRepository reports, Clock clock, EntityManager em, ProfileReview profiles) {
    this.profiles = profiles;
    this.em = em;
    this.reports = reports;
    this.clock = clock;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean accept(UUID reporter, Kind kind, String target, String reason, String note) {
    String text =
        TextPolicy.MULTILINE_LF
            .normalize(note == null ? "" : note, Report.MAX_NOTE_GRAPHEMES)
            .orElseThrow(ModerationError.NOTE::badRequest);
    String type = Report.kindName(kind);
    if (reports.existsByReporterAndKindAndTarget(reporter, type, target)) return false;
    var nickname =
        kind == Kind.PROFILE
            ? profiles.inspect(target).map(ProfileReview.Profile::nickname).orElse(null)
            : null;
    var item =
        em.createQuery(
                "from ModerationCase c where c.kind=:kind and c.target=:target",
                ModerationCase.class)
            .setParameter("kind", type)
            .setParameter("target", target)
            .setLockMode(LockModeType.PESSIMISTIC_WRITE)
            .getSingleResultOrNull();
    if (item == null) item = new ModerationCase(type, target);
    var now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    reports.saveAndFlush(
        new Report(
            reporter,
            type,
            target,
            reason,
            text.isEmpty() ? null : text,
            now,
            item.round(),
            nickname));
    boolean hide = item.accept(now);
    em.persist(item);
    em.flush();
    return hide;
  }
}
