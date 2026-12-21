package com.haroya.road.note;

import com.haroya.road.device.api.CurrentDevice;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class CardScheduleController {
  private final CardSchedules schedules;
  private final Clock clock;

  CardScheduleController(CardSchedules schedules, Clock clock) {
    this.schedules = schedules;
    this.clock = clock;
  }

  @PostMapping(path = "/api/cards/schedules", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  Card.Receipt schedule(CurrentDevice device, HttpServletRequest request)
      throws ServletException, IOException {
    Clock received = Clock.fixed(clock.instant(), clock.getZone());
    var parts = new ArrayList<CardUpload.Part>();
    for (var part : request.getParts()) {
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
