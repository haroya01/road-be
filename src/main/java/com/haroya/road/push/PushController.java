package com.haroya.road.push;

import com.haroya.road.common.ApiException;
import com.haroya.road.device.api.Viewer;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class PushController {
  private static final int PER_SECOND = 20;
  private final ArrayDeque<Instant> recent = new ArrayDeque<>();
  private final PushStore store;
  private final Clock clock;

  PushController(PushStore store, Clock clock) {
    this.store = store;
    this.clock = clock;
  }

  record Registration(String token, boolean sandbox) {}

  record Removal(String token) {}

  @PutMapping("/api/push")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void register(Viewer viewer, @RequestBody Registration request) {
    String token = token(request.token());
    reserve();
    store.register(token, request.sandbox(), viewer.isAnonymous() ? null : viewer.id());
  }

  @DeleteMapping("/api/push")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void remove(@RequestBody Removal request) {
    String token = token(request.token());
    reserve();
    store.unregister(token);
  }

  private static String token(String value) {
    if (value == null || !value.matches("(?:[0-9a-f]{2}){32,100}"))
      throw new ApiException(HttpStatus.BAD_REQUEST, "push_token");
    return value;
  }

  private synchronized void reserve() {
    Instant now = clock.instant();
    Instant cutoff = now.minusSeconds(1);
    while (!recent.isEmpty() && !recent.getFirst().isAfter(cutoff)) recent.removeFirst();
    if (recent.size() >= PER_SECOND) throw ApiException.tooMany("push_limit");
    recent.addLast(now);
  }
}
