package com.haroya.road.odpt;

import com.haroya.road.common.ApiException;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ReachController {
  private static final int LONGEST_STAY = 8 * 3600;
  private static final int LONGEST_WALK = 3600;
  private final ReachService reach;

  ReachController(ReachService reach) {
    this.reach = reach;
  }

  @GetMapping("/api/reach")
  ResponseEntity<ReachService.Answer> reach(
      @RequestParam String origin,
      @RequestParam String home,
      @RequestParam(required = false) @Nullable Integer time,
      @RequestParam(defaultValue = "0") int dwell,
      @RequestParam(defaultValue = "0") int access) {
    if (time != null && (time < 0 || time >= ReachGraph.LIMIT))
      throw ApiException.badRequest("time");
    if (dwell < 0 || dwell > LONGEST_STAY) throw ApiException.badRequest("dwell");
    if (access < 0 || access > LONGEST_WALK) throw ApiException.badRequest("access");
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(reach.answer(origin, home, time, dwell, access));
  }
}
