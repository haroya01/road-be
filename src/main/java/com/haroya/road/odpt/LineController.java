package com.haroya.road.odpt;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/lines")
class LineController {
  private final OdptRelay relay;
  private final RunningTrains trains;

  LineController(OdptRelay relay, RunningTrains trains) {
    this.relay = relay;
    this.trains = trains;
  }

  @GetMapping("/status")
  ResponseEntity<OdptRelay.Status> status() {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(relay.lineStatus());
  }

  @GetMapping("/{id}/delays")
  ResponseEntity<OdptRelay.History> delays(@PathVariable String id) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(relay.history(id));
  }

  @GetMapping("/{id}/running/{train}")
  ResponseEntity<RunningTrains.Course> course(@PathVariable String id, @PathVariable long train) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(trains.course(id, train));
  }

  @GetMapping("/{id}/running")
  ResponseEntity<RunningTrains.Running> running(@PathVariable String id) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(trains.running(id));
  }

  @GetMapping("/{id}/runs")
  ResponseEntity<RunningTrains.Running> runs(@PathVariable String id) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(trains.runs(id));
  }

  @GetMapping("/{id}/boarding")
  ResponseEntity<RunningTrains.Choice> boarding(
      @PathVariable String id, @RequestParam String from, @RequestParam String to) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(trains.boarding(id, from, to));
  }
}
