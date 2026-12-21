package com.haroya.road.common.logging;

import java.time.OffsetDateTime;
import java.util.HashMap;
import tools.jackson.databind.JsonNode;

public final class EncodedEvent {
  public static boolean valid(JsonNode node) {
    if (!node.path("@timestamp").isString()
        || !node.path("event").isString()
        || !node.path("level").isString()) return false;
    OffsetDateTime.parse(node.get("@timestamp").asString());
    var fields = new HashMap<String, Object>();
    for (var entry : node.properties()) {
      String name = entry.getKey();
      var value = entry.getValue();
      switch (name) {
        case "@timestamp", "level", "event" -> {}
        case "v" -> {
          if (!value.isInt()) return false;
          fields.put(name, value.intValue());
        }
        case "rejected" -> {
          if (!value.isIntegralNumber() || !value.canConvertToLong()) return false;
          fields.put(name, value.longValue());
        }
        default -> {
          if (!value.isString()) return false;
          fields.put(name, value.asString());
        }
      }
    }
    return LogFields.valid(node.get("event").asString(), node.get("level").asString(), fields);
  }
}
