package com.haroya.road.flag;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.Viewer;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
class FlagAccessController {
  private final FlagAccess access;

  FlagAccessController(FlagAccess access) {
    this.access = access;
  }

  @GetMapping("/api/flags/{id}/photo")
  ResponseEntity<byte[]> photo(CurrentDevice device, @PathVariable long id) {
    var viewer = new Viewer(device.id(), device.mark());
    return ResponseEntity.ok()
        .contentType(MediaType.IMAGE_JPEG)
        .cacheControl(CacheControl.noStore())
        .body(access.photo(viewer, id));
  }

  @DeleteMapping("/api/flags/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void delete(CurrentDevice device, @PathVariable long id) {
    access.delete(device.id(), id);
  }

  @PostMapping("/api/flags/{id}/hide")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void hide(CurrentDevice device, @PathVariable long id, @RequestBody JsonNode request) {
    var report = request.path("report");
    var note = request.path("note");
    if (!report.isBoolean() || !note.isString()) throw FlagError.UNREADABLE.exception();
    access.hide(new Viewer(device.id(), device.mark()), id, report.asBoolean(), note.stringValue());
  }
}
