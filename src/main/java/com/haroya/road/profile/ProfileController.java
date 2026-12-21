package com.haroya.road.profile;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.Viewer;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ProfileController {
  private final ProfileQuery profiles;

  ProfileController(ProfileQuery profiles) {
    this.profiles = profiles;
  }

  @GetMapping("/api/me")
  ProfileQuery.Me me(CurrentDevice device) {
    return profiles.me(device);
  }

  @GetMapping("/api/people/{mark}")
  ProfileQuery.Person person(Viewer viewer, @PathVariable String mark) {
    return profiles.person(viewer, mark);
  }
}
