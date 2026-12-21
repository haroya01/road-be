package com.haroya.road.note;

import com.haroya.road.device.api.CurrentDevice;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/cards/{id}")
@ResponseStatus(HttpStatus.NO_CONTENT)
class CardReactionController {
  private final CardReactions reactions;

  CardReactionController(CardReactions reactions) {
    this.reactions = reactions;
  }

  @PutMapping("/like")
  void like(CurrentDevice device, @PathVariable long id) {
    reactions.setLiked(device, id, true);
  }

  @DeleteMapping("/like")
  void unlike(CurrentDevice device, @PathVariable long id) {
    reactions.setLiked(device, id, false);
  }

  @PostMapping("/report")
  void report(CurrentDevice device, @PathVariable long id, @RequestBody JsonNode body) {
    var reason = body.path("reason");
    if (!reason.isString()) throw CardError.REPORT_REASON.exception();
    reactions.report(device, id, reason.stringValue());
  }
}
