package com.haroya.road.find;

import com.haroya.road.common.ApiException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.Base64;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ChallengeController {
  private static final int PER_SECOND = 10;
  private final ArrayDeque<Instant> issued = new ArrayDeque<>();
  private final SecureRandom random = new SecureRandom();
  private final Challenges challenges;
  private final Clock clock;

  ChallengeController(Challenges challenges, Clock clock) {
    this.challenges = challenges;
    this.clock = clock;
  }

  @PostMapping("/api/attest/challenge")
  ResponseEntity<Reply> issue() {
    Instant expires = reserve().plusSeconds(120).truncatedTo(ChronoUnit.SECONDS);
    byte[] challenge = new byte[32];
    random.nextBytes(challenge);
    challenges.insert(new AttestChallenge(challenge, expires));
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(new Reply(Base64.getEncoder().encodeToString(challenge), expires));
  }

  private synchronized Instant reserve() {
    Instant now = clock.instant();
    Instant cutoff = now.minusSeconds(1);
    while (!issued.isEmpty() && !issued.getFirst().isAfter(cutoff)) issued.removeFirst();
    if (issued.size() >= PER_SECOND) throw ApiException.tooMany("challenge_limit");
    issued.addLast(now);
    return now;
  }

  record Reply(String challenge, Instant expires) {}
}
