package com.haroya.road.showcase;

import com.haroya.road.device.api.CurrentDevice;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
class ShowcaseController {
  private final WinterCards cards;

  ShowcaseController(WinterCards cards) {
    this.cards = cards;
  }

  @GetMapping("/api/me/cards")
  CardCollection get(CurrentDevice device) {
    return cards.get(device.id());
  }

  @PutMapping("/api/me/cards")
  CardCollection put(CurrentDevice device, @RequestBody JsonNode body) {
    return cards.update(device.id(), WinterEvent.parse(body));
  }
}
