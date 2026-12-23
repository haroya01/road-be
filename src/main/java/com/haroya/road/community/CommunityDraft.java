package com.haroya.road.community;

import com.haroya.road.common.BannedWords;
import com.haroya.road.moderation.api.TextPolicy;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

record CommunityDraft(String line, String kind, String status, String body) {
  static final Duration WINDOW = Duration.ofHours(24);
  private static final Pattern LINE =
      Pattern.compile("[0-9a-f]{6,16}|(?=.{1,32}$)[a-z][a-z0-9]*(?:-[a-z0-9]+)+");
  private static final Pattern LOCATION =
      Pattern.compile(
          "[sS][0-9]{6}(?![0-9])|[\\p{IsHan}ァ-ヶー]{1,20}(?<!各)(?<!一)駅"
              + "|[-+]?\\d{1,2}\\.\\d+[,、\\s]+[-+]?\\d{1,3}\\.\\d+",
          Pattern.UNICODE_CHARACTER_CLASS);

  static CommunityDraft from(JsonNode request, Instant now) {
    String line = required(request.path("line"));
    String kind = required(request.path("kind"));
    boolean service = "service".equals(kind);
    if (!LINE.matcher(line).matches() || (!service && !"murmur".equals(kind))) {
      throw CommunityError.FORBIDDEN.exception();
    }
    checkAccess(request.path("access"), line, now);
    String status = status(request.path("status"));
    if (service != (status != null)) {
      throw CommunityError.BODY_LENGTH.exception();
    }
    String body =
        TextPolicy.MULTILINE_LF
            .normalize(required(request.path("body")), service ? 80 : 200)
            .filter(text -> service || !text.isEmpty())
            .orElseThrow(CommunityError.BODY_LENGTH::exception);
    if (LOCATION.matcher(Normalizer.normalize(body, Normalizer.Form.NFKC)).find()) {
      throw CommunityError.LOCATION.exception();
    }
    BannedWords.reject(body);
    return new CommunityDraft(line, kind, status, body);
  }

  private static String required(JsonNode field) {
    if (!field.isString()) throw CommunityError.FORBIDDEN.exception();
    return field.stringValue();
  }

  private static String status(JsonNode field) {
    if (field.isMissingNode() || field.isNull()) return null;
    String value = required(field);
    return switch (value) {
      case "delay", "stopped", "crowded", "resumed" -> value;
      case "normal", "notice" -> throw CommunityError.BODY_LENGTH.exception();
      default -> throw CommunityError.FORBIDDEN.exception();
    };
  }

  private static void checkAccess(JsonNode access, String line, Instant now) {
    if (!line.equals(required(access.path("line")))) {
      throw CommunityError.FORBIDDEN.exception();
    }
    Duration window =
        switch (required(access.path("event"))) {
          case "here", "riding" -> Duration.ofMinutes(5);
          case "alighted" -> WINDOW;
          default -> throw CommunityError.FORBIDDEN.exception();
        };
    try {
      Instant at = Instant.parse(required(access.path("at")));
      if (at.isAfter(now.plusSeconds(60)) || !at.isAfter(now.minus(window))) {
        throw CommunityError.FORBIDDEN.exception();
      }
    } catch (DateTimeParseException e) {
      throw CommunityError.FORBIDDEN.exception();
    }
  }
}
