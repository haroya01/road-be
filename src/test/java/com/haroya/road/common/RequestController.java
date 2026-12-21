package com.haroya.road.common;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
class RequestController {
  record Meta(int count) {}

  @PostMapping("/test/upload")
  int upload(
      @RequestPart Meta meta,
      @RequestPart MultipartFile image,
      @RequestPart(required = false) List<MultipartFile> backPhotos) {
    return 1 + (backPhotos == null ? 0 : backPhotos.size());
  }

  @PostMapping("/test/json")
  int json(@RequestBody Meta meta) {
    return meta.count();
  }

  @GetMapping("/test/number")
  int number(@RequestParam int value) {
    return value;
  }
}
