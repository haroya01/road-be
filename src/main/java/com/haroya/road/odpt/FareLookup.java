package com.haroya.road.odpt;

import com.haroya.road.odpt.FeedStore.Saved;
import com.haroya.road.odpt.OdptRelay.Fare;
import com.haroya.road.odpt.OdptTokens.Feed;
import com.haroya.road.odpt.Operator.FeedType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

final class FareLookup {
  static final int PER_MINUTE = 30;
  static final int PER_DAY = 3000;

  record Trip(Feed feed, String from, String to) {
    String pair() {
      return from + ":" + to;
    }
  }

  private final Clock clock;
  private final OdptClient client;
  private final FeedPolicy policy;
  private final CallBudget budget;

  FareLookup(Clock clock, OdptClient client, FeedPolicy policy) {
    this.clock = clock;
    this.client = client;
    this.policy = policy;
    budget = new CallBudget(clock, PER_MINUTE, PER_DAY);
  }

  Saved<List<Fare>> load(Trip trip, StationIndex.Links index) {
    var result = trip.feed().request(FeedType.FARES, () -> find(trip, index));
    Instant now = clock.instant();
    if (!result.isEmpty()) return Saved.weekly(result, now);
    Instant until = now.plus(Duration.ofDays(1));
    return new Saved<>(result, until, until);
  }

  private List<Fare> find(Trip trip, StationIndex.Links index) {
    var op = trip.feed().operator();
    var origins = index.codes(trip.from());
    var destinations = index.codes(trip.to());
    if (origins.isEmpty() || destinations.isEmpty()) return List.of();
    budget.take();
    var combined =
        policy.once()
            ? client.fares(trip.feed(), String.join(",", origins), String.join(",", destinations))
            : null;
    for (String from : origins) {
      for (String to : destinations) {
        var rows = combined != null ? combined : client.fares(trip.feed(), from, to);
        for (var row : rows) {
          if (!from.equals(row.path("odpt:fromStation").asString(""))
              || !to.equals(row.path("odpt:toStation").asString(""))) continue;
          int ic = row.path("odpt:icCardFare").asInt(-1);
          int ticket = row.path("odpt:ticketFare").asInt(-1);
          if (ic > 0 && ticket >= 0)
            return List.of(
                new Fare(
                    op.id(),
                    op.owner(),
                    ic,
                    ticket,
                    FeedTime.instant(row, "dc:date"),
                    clock.instant().truncatedTo(ChronoUnit.SECONDS)));
        }
      }
    }
    return List.of();
  }
}
