package com.haroya.road.push;

import com.haroya.road.common.ApiException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RideQuestionController {
  static final Duration APART = Duration.ofMinutes(5);
  static final int PER_SECOND = 20;
  static final int REMEMBERED = 10_000;
  private final Apns apns;
  private final Clock clock;
  private final ArrayDeque<Instant> recent = new ArrayDeque<>();
  private final LinkedHashMap<String, Instant> asked = new LinkedHashMap<>();

  RideQuestionController(Apns apns, Clock clock) {
    this.apns = apns;
    this.clock = clock;
  }

  enum Kind {
    ride,
    station
  }

  record Question(String token, boolean sandbox, Kind kind) {}

  @PostMapping("/api/rides/question")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void ask(@RequestBody Question request) {
    String token = request.token();
    if (token == null || !token.matches("(?:[0-9a-f]{2}){32,256}"))
      throw ApiException.badRequest("push_token");
    reserve(token);
    var result =
        apns.start(
            request.kind() == Kind.station ? LiveCard.STATION : LiveCard.QUESTION,
            new PushDevice.Address(0, token, request.sandbox()));
    if (result != Apns.Result.SENT) throw new ApiException(HttpStatus.BAD_GATEWAY, "card_not_sent");
  }

  private synchronized void reserve(String token) {
    Instant now = clock.instant();
    asked.values().removeIf(at -> !at.isAfter(now.minus(APART)));
    while (!recent.isEmpty() && !recent.getFirst().isAfter(now.minusSeconds(1)))
      recent.removeFirst();
    if (asked.containsKey(token) || asked.size() >= REMEMBERED || recent.size() >= PER_SECOND)
      throw ApiException.tooMany("card_limit");
    recent.addLast(now);
    asked.put(token, now);
  }
}
