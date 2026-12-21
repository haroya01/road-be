package com.haroya.road.moderation;

import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import com.haroya.road.moderation.api.ReportQuery;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true, propagation = Propagation.MANDATORY)
class DatabaseReportQuery implements ReportQuery {
  private final ReportRepository reports;

  DatabaseReportQuery(ReportRepository reports) {
    this.reports = reports;
  }

  @Override
  public Set<String> reportedBy(Viewer viewer, Kind kind) {
    return viewer.isAnonymous()
        ? Set.of()
        : Set.copyOf(reports.targets(viewer.id(), Report.kindName(kind)));
  }

  @Override
  public long count(Kind kind, String target) {
    return reports.countByKindAndTarget(Report.kindName(kind), target);
  }
}
