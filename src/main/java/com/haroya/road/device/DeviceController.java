package com.haroya.road.device;

import com.haroya.road.device.api.CurrentDevice;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class DeviceController {
  private final Devices devices;

  DeviceController(Devices devices) {
    this.devices = devices;
  }

  record NicknameRequest(String nickname) {}

  record Me(String nickname, String mark, boolean recordPublic, Instant recordUpdatedAt) {}

  @PostMapping("/api/devices")
  @ResponseStatus(HttpStatus.CREATED)
  Devices.Issued register(@RequestBody NicknameRequest request) {
    return devices.register(request.nickname());
  }

  @PatchMapping("/api/devices/me")
  Devices.Updated rename(CurrentDevice device, @RequestBody NicknameRequest request) {
    return devices.rename(device, request.nickname());
  }

  @GetMapping("/api/me")
  Me me(CurrentDevice device) {
    return new Me(device.nickname(), device.mark(), false, null);
  }
}
