package com.haroya.road.moderation.api;

import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.ReportIntake.Kind;
import java.util.Set;

public interface ReportQuery {
  Set<String> reportedBy(Viewer viewer, Kind kind);

  long count(Kind kind, String target);
}
