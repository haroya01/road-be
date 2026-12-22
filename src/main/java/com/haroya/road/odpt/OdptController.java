package com.haroya.road.odpt;

import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/odpt")
class OdptController implements AutoCloseable {
  private final OdptRelay relay;
  private final ExecutorService background = Executors.newVirtualThreadPerTaskExecutor();
  private final Published trains;
  private final Published notices;

  OdptController(OdptRelay relay, ObjectMapper mapper, Clock clock, FeedPolicy policy) {
    this.relay = relay;
    trains =
        new Published(
            () -> mapper.writeValueAsBytes(relay.trains()),
            clock,
            policy.challengeEnd(),
            background);
    notices =
        new Published(
            () -> mapper.writeValueAsBytes(relay.notices()),
            clock,
            policy.challengeEnd(),
            background);
  }

  @GetMapping("/trains")
  ResponseEntity<byte[]> trains(
      @RequestHeader(name = HttpHeaders.ACCEPT_ENCODING, defaultValue = "") String accepted) {
    return shared(trains.get(), accepted);
  }

  @GetMapping("/notices")
  ResponseEntity<byte[]> notices(
      @RequestHeader(name = HttpHeaders.ACCEPT_ENCODING, defaultValue = "") String accepted) {
    return shared(notices.get(), accepted);
  }

  @GetMapping("/fares")
  ResponseEntity<OdptRelay.Result<OdptRelay.Fare>> fares(
      @RequestParam String from, @RequestParam String to) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(relay.fares(from, to));
  }

  private static ResponseEntity<byte[]> shared(Published.Page page, String accepted) {
    boolean gzip = accepted.contains("gzip");
    var response =
        ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .contentType(MediaType.APPLICATION_JSON)
            .header(HttpHeaders.VARY, HttpHeaders.ACCEPT_ENCODING);
    if (gzip) response.header(HttpHeaders.CONTENT_ENCODING, "gzip");
    return response.body(page.body(gzip));
  }

  @Override
  public void close() {
    background.shutdownNow();
  }
}
