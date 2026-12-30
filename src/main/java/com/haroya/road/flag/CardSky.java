package com.haroya.road.flag;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.haroya.road.common.BannedWords;
import com.haroya.road.moderation.api.TextPolicy;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.util.Set;
import tools.jackson.databind.JsonNode;

@Embeddable
@JsonInclude(JsonInclude.Include.NON_NULL)
record CardSky(
    @Column(name = "sky_label", length = 160) String label,
    @Column(length = 8) String effect,
    Boolean night,
    @Column(length = 8) String intensity,
    @Column(length = 16) String credit) {
  private static final Set<String> EFFECTS = Set.of("clear", "clouds", "rain", "snow");
  private static final Set<String> INTENSITIES = Set.of("light", "normal", "heavy");

  static CardSky read(JsonNode value) {
    if (value.isMissingNode() || value.isNull()) return null;
    var intensity = value.path("intensity");
    var night = value.path("night");
    if (!night.isBoolean()
        || !value.path("label").isString()
        || !EFFECTS.contains(value.path("effect").asString(""))
        || !(intensity.isMissingNode()
            || intensity.isNull()
            || INTENSITIES.contains(intensity.asString("")))
        || !"apple".equals(value.path("credit").asString(""))) throw FlagError.SKY.exception();
    String label =
        TextPolicy.SINGLE_LINE
            .normalize(value.path("label").asString(), 16)
            .filter(s -> !s.isBlank())
            .orElseThrow(FlagError.SKY::exception);
    BannedWords.reject(label);
    return new CardSky(
        label,
        value.path("effect").asString(),
        night.asBoolean(),
        intensity.isString() ? intensity.asString() : null,
        "apple");
  }
}
