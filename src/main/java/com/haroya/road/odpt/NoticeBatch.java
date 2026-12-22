package com.haroya.road.odpt;

import com.haroya.road.common.ApiException;
import com.haroya.road.odpt.OdptRelay.Notice;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import tools.jackson.databind.JsonNode;

record NoticeBatch(List<Notice> items, int unmapped, int invalidDates) {
  static NoticeBatch parse(Operator op, List<JsonNode> rows, Instant now, Instant accessEnd) {
    var items = new ArrayList<Notice>();
    int unmapped = 0;
    int invalidDates = 0;
    for (var row : rows) {
      String text = row.at("/odpt:trainInformationText/ja").asString("");
      if (text.isBlank()) continue;
      var railway = row.path("odpt:railway");
      boolean company =
          railway.isNull()
              || railway.isMissingNode()
              || (railway.isString() && railway.asString().isBlank());
      var routes = op.routes(railway.asString(""));
      if (!company && routes.isEmpty()) {
        unmapped++;
        continue;
      }
      try {
        Instant provider = FeedTime.validity(row);
        Instant expires =
            FeedTime.earlier(provider, FeedTime.earlier(now.plusSeconds(600), accessEnd));
        Instant date = FeedTime.reportedAt(row, now);
        if (!now.isBefore(expires)) continue;
        Instant origin = OdptRelay.instant(row, "odpt:timeOfOrigin");
        for (String line : company ? Collections.<String>singletonList(null) : routes) {
          items.add(
              new Notice(
                  op.id(),
                  line,
                  text,
                  row.at("/odpt:trainInformationStatus/ja").asString(null),
                  date,
                  railway.asString(null),
                  row.at("/odpt:trainInformationCause/ja").asString(null),
                  row.at("/odpt:trainInformationRange/ja").asString(null),
                  row.path("odpt:stationFrom").asString(null),
                  row.path("odpt:stationTo").asString(null),
                  row.path("odpt:railDirection").asString(null),
                  origin,
                  now,
                  provider,
                  expires));
        }
      } catch (ApiException malformed) {
        invalidDates++;
      }
    }
    return new NoticeBatch(List.copyOf(items), unmapped, invalidDates);
  }
}
