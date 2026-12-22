package com.haroya.road.legacy;

import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.Viewer;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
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
class NoteController {
  private static final Set<String> CATEGORIES =
      Set.of("service", "murmur", "chat", "note", "gourmet", "sight");
  private static final Pattern STATION = Pattern.compile("s[0-9]{6}");
  private static final int PAGE = 30;
  private static final long LAST_SECOND = Instant.parse("9999-12-31T23:59:59Z").getEpochSecond();
  private final NoteRead read;
  private final NoteWrite write;

  NoteController(NoteRead read, NoteWrite write) {
    this.read = read;
    this.write = write;
  }

  @GetMapping("/api/notes")
  NoteRead.Page timeline(
      Viewer viewer,
      @RequestParam(required = false) Long before,
      @RequestParam(required = false) String stations,
      @RequestParam(required = false) String category,
      @RequestParam(required = false) Long since,
      @RequestParam(defaultValue = "" + PAGE) int limit) {
    if (category != null && !CATEGORIES.contains(category)) throw NoteError.CATEGORY.exception();
    if (since != null && (since < 0 || since > LAST_SECOND)) throw NoteError.SINCE.exception();
    var filter =
        new NoteQuery.Filter(
            before,
            stations(stations),
            category,
            since == null ? null : Instant.ofEpochSecond(since));
    return read.timeline(viewer, filter, Math.clamp(limit, 1, PAGE));
  }

  private static List<String> stations(String raw) {
    if (raw == null || raw.isBlank()) return List.of();
    var ids = List.of(raw.split(",", -1));
    if (ids.size() > 600) throw NoteError.STATIONS.exception();
    if (!ids.stream().allMatch(STATION.asMatchPredicate())) throw NoteError.STATION.exception();
    return ids;
  }

  @GetMapping("/api/notes/{id}/replies")
  NoteRead.Page replies(
      Viewer viewer,
      @PathVariable long id,
      @RequestParam(defaultValue = "0") long after,
      @RequestParam(defaultValue = "" + PAGE) int limit) {
    return read.replies(viewer, id, after, Math.clamp(limit, 1, PAGE));
  }

  @PostMapping("/api/notes/{id}/replies")
  @ResponseStatus(HttpStatus.CREATED)
  Note.Item reply(CurrentDevice device, @PathVariable long id, @RequestBody JsonNode request) {
    return write.reply(device, id, request.path("body"));
  }

  @DeleteMapping("/api/notes/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void delete(CurrentDevice device, @PathVariable long id) {
    write.delete(device, id);
  }

  @PostMapping("/api/notes/{id}/reports")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void report(CurrentDevice device, @PathVariable long id, @RequestBody JsonNode request) {
    write.report(device, id, request.path("reason"));
  }

  @PutMapping("/api/notes/{id}/like")
  NoteWrite.LikeState like(CurrentDevice device, @PathVariable long id) {
    return write.setLiked(device, id, true);
  }

  @DeleteMapping("/api/notes/{id}/like")
  NoteWrite.LikeState unlike(CurrentDevice device, @PathVariable long id) {
    return write.setLiked(device, id, false);
  }
}
