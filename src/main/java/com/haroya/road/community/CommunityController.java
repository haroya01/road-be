package com.haroya.road.community;

import com.haroya.road.community.AgreementRepository.Tally;
import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.BlockWrite;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
class CommunityController {
  private final Community community;
  private final CommunityModeration moderation;
  private final CommunityFeed feed;

  CommunityController(Community community, CommunityModeration moderation, CommunityFeed feed) {
    this.community = community;
    this.moderation = moderation;
    this.feed = feed;
  }

  @GetMapping({"/api/community", "/api/community/{id}/replies"})
  CommunityFeed.Page page(
      Viewer viewer,
      @PathVariable(required = false) Long id,
      @RequestParam(required = false) String lines,
      @RequestParam(required = false) String kind,
      @RequestParam(required = false) Long before) {
    return feed.page(
        viewer,
        id,
        new CommunityQuery.Filter(
            lines == null ? List.of() : List.of(lines.split(",", -1)), kind, before));
  }

  @DeleteMapping("/api/community/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void delete(CurrentDevice device, @PathVariable long id) {
    moderation.delete(device, id);
  }

  @PutMapping("/api/community/{id}/block")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void block(CurrentDevice device, @PathVariable long id) {
    BlockWrite.put("community_blocks.PRIMARY", () -> moderation.block(device, id));
  }

  @PostMapping("/api/community/{id}/reports")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void report(CurrentDevice device, @PathVariable long id, @RequestBody JsonNode request) {
    var reason = request.path("reason");
    if (!reason.isString()) throw CommunityError.REPORT_REASON.exception();
    moderation.report(device, id, reason.stringValue());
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

  @PutMapping("/api/community/{id}/agreement")
  Tally agree(CurrentDevice device, @PathVariable long id, @RequestParam boolean on) {
    return community.agree(device, id, on);
  }

  @PutMapping("/api/community/official/agreement")
  Tally agreeOfficial(
      CurrentDevice device,
      @RequestParam String line,
      @RequestParam Instant issuedAt,
      @RequestParam boolean on) {
    return community.agreeOfficial(device, line, issuedAt, on);
  }
}
