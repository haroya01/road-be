package com.haroya.road.calendar;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class EventsController {
  private final EventCatalog catalog;

  EventsController(EventCatalog catalog) {
    this.catalog = catalog;
  }

  @GetMapping(value = "/api/events", produces = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<String> events() {
    var version = catalog.current();
    return ResponseEntity.ok().eTag(version.etag()).body(version.json());
  }
}
