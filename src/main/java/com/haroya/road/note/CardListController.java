package com.haroya.road.note;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.Viewer;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class CardListController {
  private final CardLists lists;

  CardListController(CardLists lists) {
    this.lists = lists;
  }

  @GetMapping("/api/cards/mine/shared")
  ResponseEntity<CardLists.SharedPage> shared(
      CurrentDevice device, @RequestParam(required = false) String cursor) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(lists.shared(device.id(), CardCursor.decode(cursor)));
  }

  @GetMapping("/api/cards/stories")
  CardLists.Page stories(
      Viewer viewer,
      @RequestParam(defaultValue = "new") String sort,
      @RequestParam(required = false) String cursor) {
    return switch (sort) {
      case "new" -> lists.stories(viewer, CardLists.Sort.NEW, cursor);
      case "popular" -> lists.stories(viewer, CardLists.Sort.POPULAR, cursor);
      default -> throw CardError.INVALID.exception();
    };
  }

  @GetMapping("/api/stations/{id}/cards")
  CardLists.Page station(
      Viewer viewer, @PathVariable String id, @RequestParam(required = false) String cursor) {
    return lists.station(viewer, id, CardCursor.decode(cursor));
  }

  @GetMapping("/api/people/{mark}/cards")
  CardLists.Page person(
      Viewer viewer, @PathVariable String mark, @RequestParam(required = false) String cursor) {
    return lists.person(viewer, mark, CardCursor.decode(cursor));
  }
}
