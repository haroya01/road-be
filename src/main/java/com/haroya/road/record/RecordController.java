package com.haroya.road.record;

import com.haroya.road.device.api.CurrentDevice;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
class RecordController {
  private final Records records;

  RecordController(Records records) {
    this.records = records;
  }

  @PutMapping("/api/me/record")
  Records.Uploaded replace(CurrentDevice device, @RequestBody JsonNode request) {
    return records.replace(device.id(), request);
  }

  @DeleteMapping("/api/me/record")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void withdraw(CurrentDevice device) {
    records.withdraw(device.id());
  }
}
