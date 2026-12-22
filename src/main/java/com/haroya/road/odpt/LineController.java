package com.haroya.road.odpt;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/lines")
class LineController {
  private final OdptRelay relay;

  LineController(OdptRelay relay) {
    this.relay = relay;
  }

  @GetMapping("/status")
  ResponseEntity<OdptRelay.Status> status() {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(relay.lineStatus());
  }

  @GetMapping("/{id}/delays")
  ResponseEntity<OdptRelay.History> delays(@PathVariable String id) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(relay.history(id));
  }
}
