package com.haroya.road.odpt;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/odpt")
class OdptController {
  private final OdptRelay relay;

  OdptController(OdptRelay relay) {
    this.relay = relay;
  }

  @GetMapping("/trains")
  ResponseEntity<TrainBoard> trains() {
    return response(relay.trains());
  }

  @GetMapping("/fares")
  ResponseEntity<OdptRelay.Result<OdptRelay.Fare>> fares(
      @RequestParam String from, @RequestParam String to) {
    return response(relay.fares(from, to));
  }

  @GetMapping("/notices")
  ResponseEntity<OdptRelay.Result<OdptRelay.Notice>> notices() {
    return response(relay.notices());
  }

  private static <T> ResponseEntity<T> response(T value) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
  }
}
