package com.haroya.road.device;

import com.haroya.road.device.api.CurrentDevice;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class DeviceController {
  private final Devices devices;

  DeviceController(Devices devices) {
    this.devices = devices;
  }

  record NicknameRequest(String nickname) {}

  @PatchMapping("/api/devices/me")
  Devices.Updated rename(CurrentDevice device, @RequestBody NicknameRequest request) {
    return devices.rename(device, request.nickname());
  }
}
