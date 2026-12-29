package com.haroya.road.erasure;

import com.haroya.road.device.api.CurrentDevice;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ErasureController {
  private final AccountErasure erasure;

  ErasureController(AccountErasure erasure) {
    this.erasure = erasure;
  }

  @DeleteMapping("/api/me")
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public ResponseEntity<Void> erase(CurrentDevice device) {
    boolean queued = erasure.remove(device);
    return ResponseEntity.noContent().header("Apple-Revoke", queued ? "queued" : "manual").build();
  }
}
