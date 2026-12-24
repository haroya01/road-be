package com.haroya.road.catalog;

import com.haroya.road.common.ApiException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.DigestUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class CatalogController {
  private final Catalog catalog;

  CatalogController(Catalog catalog) {
    this.catalog = catalog;
  }

  @GetMapping(value = "/api/catalog", produces = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<byte[]> cards() {
    byte[] body =
        ("{\"cards\":[" + String.join(",", catalog.live()) + "]}")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noCache())
        .eTag(DigestUtils.md5DigestAsHex(body))
        .body(body);
  }

  @GetMapping("/api/catalog/{code}/{hash}")
  ResponseEntity<Void> photo(@PathVariable String code, @PathVariable String hash) {
    var link =
        catalog
            .link(code, hash)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "not_found"));
    return ResponseEntity.status(HttpStatus.FOUND)
        .cacheControl(CacheControl.noStore())
        .location(link)
        .build();
  }
}
