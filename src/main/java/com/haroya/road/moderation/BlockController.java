package com.haroya.road.moderation;

import com.haroya.road.device.api.CurrentDevice;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class BlockController {
  private final Blocks blocks;

  BlockController(Blocks blocks) {
    this.blocks = blocks;
  }

  @PutMapping("/api/people/{mark}/block")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void block(CurrentDevice device, @PathVariable String mark) {
    try {
      blocks.block(device, mark);
    } catch (DataIntegrityViolationException e) {
      if (!isDuplicate(e)) throw e;
    }
  }

  private static boolean isDuplicate(DataIntegrityViolationException e) {
    return e.getCause() instanceof ConstraintViolationException violation
        && violation.getErrorCode() == 1062
        && "blocks.PRIMARY".equals(violation.getConstraintName());
  }

  @DeleteMapping("/api/people/{mark}/block")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void unblock(CurrentDevice device, @PathVariable String mark) {
    blocks.unblock(device, mark);
  }

  @GetMapping("/api/me/blocks")
  Blocks.Page page(
      CurrentDevice device,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "" + Blocks.PAGE_SIZE) int limit) {
    return blocks.page(device, cursor, limit);
  }
}
