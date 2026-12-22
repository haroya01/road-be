package com.haroya.road.note;

import com.haroya.road.config.UploadLimit;
import com.haroya.road.device.api.CurrentDevice;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class CardScheduleController {
  private final CardSchedules schedules;
  private final Clock clock;
  private final UploadLimit uploads;

  CardScheduleController(CardSchedules schedules, Clock clock, UploadLimit uploads) {
    this.schedules = schedules;
    this.clock = clock;
    this.uploads = uploads;
  }

  @GetMapping("/api/cards/mine")
  List<Card.Receipt> mine(CurrentDevice device) {
    return schedules.mine(device.id(), clock.instant());
  }

  @DeleteMapping("/api/cards/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void withdraw(CurrentDevice device, @PathVariable long id) {
    schedules.withdraw(device.id(), id);
  }

  @PostMapping(path = "/api/cards/schedules", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  Card.Receipt schedule(
      CurrentDevice device, HttpServletRequest request, HttpServletResponse response)
      throws ServletException, IOException {
    Clock received = Clock.fixed(clock.instant(), clock.getZone());
    var receivedParts = request.getParts();
    try (var slot = uploads.acquire(response)) {
      var parts = new ArrayList<CardUpload.Part>();
      for (var part : receivedParts) {
        try (var input = part.getInputStream()) {
          parts.add(new CardUpload.Part(part.getName(), input.readAllBytes()));
        }
      }
      CardUpload upload;
      try {
        upload = CardUpload.prepare(parts);
      } catch (CardMeta.InvalidRequestId e) {
        throw CardError.REQUEST_ID.exception();
      } catch (IllegalArgumentException e) {
        throw CardError.INVALID.exception();
      }
      return schedules.schedule(device.id(), upload, received);
    }
  }
}
