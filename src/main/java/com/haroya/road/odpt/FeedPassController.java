package com.haroya.road.odpt;

import com.haroya.road.common.ApiException;
import com.haroya.road.find.api.AppProof;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class FeedPassController {
  private final AppProof proof;
  private final FeedPasses passes;

  FeedPassController(AppProof proof, FeedPasses passes) {
    this.proof = proof;
    this.passes = passes;
  }

  @PostMapping("/api/odpt/pass")
  @Transactional
  ResponseEntity<FeedPasses.Issued> issue(@RequestBody AppProof.Request request) {
    var payload = proof.check(request).payload();
    if (payload.size() != 2 || !"feed".equals(payload.path("purpose").stringValue("")))
      throw ApiException.badRequest("feed_pass");
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(passes.issue());
  }
}
