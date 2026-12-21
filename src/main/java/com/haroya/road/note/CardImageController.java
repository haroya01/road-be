package com.haroya.road.note;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/cards/{id}")
class CardImageController {
  private final CardImageStore images;

  CardImageController(CardImageStore images) {
    this.images = images;
  }

  @GetMapping("/image")
  ResponseEntity<Void> image(@PathVariable long id) {
    return redirect(id, "front", 0);
  }

  @GetMapping("/thumb")
  ResponseEntity<Void> thumb(@PathVariable long id) {
    return redirect(id, "thumb", 0);
  }

  @GetMapping("/back/{n}")
  ResponseEntity<Void> back(@PathVariable long id, @PathVariable String n) {
    int position;
    try {
      position = Integer.parseInt(n);
    } catch (NumberFormatException e) {
      throw CardError.NOT_FOUND.exception();
    }
    return redirect(id, "back", position);
  }

  private ResponseEntity<Void> redirect(long id, String role, int position) {
    var url = images.presign(id, role, position).orElseThrow(CardError.NOT_FOUND::exception);
    return ResponseEntity.status(HttpStatus.FOUND)
        .cacheControl(CacheControl.noStore())
        .location(url)
        .build();
  }
}
