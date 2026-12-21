package com.haroya.road.showcase;

import com.haroya.road.common.ApiException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import tools.jackson.databind.JsonNode;

final class WinterEvent {
  static final String ID = "winter-2026";
  static final int VERSION = 1;
  private static final Instant START = OffsetDateTime.parse("2026-12-11T00:00+09:00").toInstant();
  private static final Instant END = OffsetDateTime.parse("2027-01-12T00:00+09:00").toInstant();
  private static final Instant DEADLINE = END.plus(72, ChronoUnit.HOURS);

  static boolean finalized(Instant now) {
    return !now.isBefore(DEADLINE);
  }

  static void requireOpen(Instant now) {
    if (now.isBefore(START) || finalized(now)) throw ApiException.badRequest("winter_closed");
  }

  enum Action {
    JOIN,
    SYNC,
    LEAVE
  }

  record Update(Action action, int count) {}

  static Update parse(JsonNode body) {
    var version = body.path("version");
    if (!ID.equals(body.path("eventId").asString(""))
        || !version.isInt()
        || version.intValue() != VERSION) {
      throw ApiException.badRequest("winter_event");
    }
    var action =
        switch (body.path("action").asString("")) {
          case "join" -> Action.JOIN;
          case "sync" -> Action.SYNC;
          case "leave" -> Action.LEAVE;
          default -> throw ApiException.badRequest("card_action");
        };
    if (action == Action.LEAVE) {
      if (body.size() != 3) throw ApiException.badRequest("card_action");
      return new Update(action, 0);
    }
    var count = body.path("count");
    if (body.size() != 4 || !count.isInt() || count.intValue() < 0 || count.intValue() > 10000) {
      throw ApiException.badRequest("winter_count");
    }
    return new Update(action, count.intValue());
  }

  private WinterEvent() {}
}
