package com.haroya.road.flag;

import com.haroya.road.common.BannedWords;
import com.haroya.road.config.UploadLimit;
import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.Viewer;
import com.haroya.road.moderation.api.TextPolicy;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@RestController
class FlagController {
  private static final int MAX_BASE64_BYTES = Math.ceilDiv(FlagJpeg.MAX_BYTES, 3) * 4;
  private static final int MAX_ESCAPED_TEXT_BYTES =
      (PeopleFlag.MAX_TITLE_GRAPHEMES + PeopleFlag.MAX_BODY_GRAPHEMES)
          * TextPolicy.CODE_POINT_LIMIT_MULTIPLIER
          * 12;
  private static final int OTHER_FIELDS_BYTES = 4096;
  private static final int MAX_JSON_BYTES =
      MAX_BASE64_BYTES + MAX_ESCAPED_TEXT_BYTES + OTHER_FIELDS_BYTES;

  private static final int MAX_SYNC_BYTES = 64 * 1024;
  private final FlagDays days;
  private final FlagShelf shelf;
  private final FlagRepository flags;
  private final Clock clock;
  private final UploadLimit uploads;
  private final JsonMapper mapper;
  private final Map<String, Station> stations;

  FlagController(
      FlagRepository flags,
      FlagDays days,
      FlagShelf shelf,
      Clock clock,
      JsonMapper mapper,
      UploadLimit uploads)
      throws IOException {
    this.days = days;
    this.shelf = shelf;
    this.flags = flags;
    this.clock = clock;
    this.uploads = uploads;
    this.mapper = mapper;
    stations = Station.load();
  }

  @PostMapping(value = "/api/flags/sync", consumes = MediaType.APPLICATION_JSON_VALUE)
  FlagShelf.Result sync(CurrentDevice device, InputStream input) throws IOException {
    JsonNode events = read(input, MAX_SYNC_BYTES);
    if (!events.isArray()) throw FlagError.UNREADABLE.exception();
    var history = new ArrayList<Alight>();
    for (var event : events) history.add(claim(event, FlagError.SYNC_ALIGHT));
    var viewer = new Viewer(device.id(), device.mark());
    var now = clock.instant();
    days.distribute(viewer, now, history);
    return shelf.read(viewer, FlagHandout.dayOf(now));
  }

  @PostMapping(value = "/api/flags", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  PeopleFlag.Planted plant(CurrentDevice device, InputStream input, HttpServletResponse response)
      throws IOException {
    JsonNode post = read(input, MAX_JSON_BYTES);
    if (!post.isObject()) throw FlagError.UNREADABLE.exception();
    Instant now = clock.instant();
    Alight claim = claim(post.path("alight"), FlagError.ALIGHT);
    if (Alight.validate(claim, stations, now) != Alight.Validation.VALID)
      throw FlagError.ALIGHT.exception();
    UUID requestId = requestId(post.path("requestId"));
    String title = text(post.path("title"), TextPolicy.SINGLE_LINE, PeopleFlag.MAX_TITLE_GRAPHEMES);
    String body = text(post.path("body"), TextPolicy.MULTILINE_LF, PeopleFlag.MAX_BODY_GRAPHEMES);
    var photo = post.path("photo");
    try (var slot = photo.isMissingNode() || photo.isNull() ? null : uploads.acquire(response)) {
      byte[] jpeg = FlagJpeg.prepare(photo);
      var flag = new PeopleFlag(device.id(), requestId, claim.station(), title, body, jpeg, now);
      try {
        flags.insert(flag, jpeg);
        return flag.planted(device.nickname());
      } catch (DataIntegrityViolationException e) {
        if (!(e.getCause() instanceof ConstraintViolationException violation)
            || violation.getErrorCode() != 1062
            || !"people_flags.people_flags_request".equals(violation.getConstraintName())) throw e;
        var previous = flags.existing(device.id(), flag.requestHash());
        if (!previous.matches(flag)) throw FlagError.CONFLICT.exception();
        return previous.planted(device.nickname());
      }
    }
  }

  private JsonNode read(InputStream input, int limit) throws IOException {
    byte[] bytes = input.readNBytes(limit + 1);
    if (bytes.length > limit) throw new MaxUploadSizeExceededException(limit);
    try {
      return mapper
          .reader()
          .with(
              DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
              DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
          .readTree(bytes);
    } catch (JacksonException e) {
      throw FlagError.UNREADABLE.exception();
    }
  }

  private static Alight claim(JsonNode node, FlagError error) {
    JsonNode time = node.path("time");
    if (!node.path("station").isString()
        || !node.path("line").isString()
        || !node.path("ride").isString()
        || !time.isIntegralNumber()
        || !time.canConvertToLong()
        || !node.path("verified").isBoolean()) throw error.exception();
    return new Alight(
        node.path("station").stringValue(),
        node.path("line").stringValue(),
        node.path("ride").stringValue(),
        time.asLong(),
        node.path("verified").asBoolean());
  }

  private static UUID requestId(JsonNode node) {
    if (!node.isString()) throw FlagError.REQUEST_ID.exception();
    try {
      UUID id = UUID.fromString(node.asString());
      if (!id.toString().equalsIgnoreCase(node.asString())) throw FlagError.REQUEST_ID.exception();
      return id;
    } catch (IllegalArgumentException e) {
      throw FlagError.REQUEST_ID.exception();
    }
  }

  private static String text(JsonNode node, TextPolicy policy, int max) {
    if (!node.isString()) throw FlagError.TEXT.exception();
    String text =
        policy
            .normalize(node.asString(), max)
            .filter(s -> !s.isBlank())
            .orElseThrow(FlagError.TEXT::exception);
    BannedWords.reject(text);
    return text;
  }
}
