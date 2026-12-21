package com.haroya.road.community;

import com.haroya.road.device.api.CurrentDevice;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
class CommunityController {
  private final Community community;

  CommunityController(Community community) {
    this.community = community;
  }

  @PostMapping("/api/community")
  @ResponseStatus(HttpStatus.CREATED)
  CommunityPost.Item post(CurrentDevice device, @RequestBody JsonNode draft) {
    return community.publish(device, null, draft);
  }

  @PostMapping("/api/community/{id}/replies")
  @ResponseStatus(HttpStatus.CREATED)
  CommunityPost.Item reply(
      CurrentDevice device, @PathVariable long id, @RequestBody JsonNode draft) {
    return community.publish(device, id, draft);
  }
}
