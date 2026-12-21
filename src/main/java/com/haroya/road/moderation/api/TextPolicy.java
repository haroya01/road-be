package com.haroya.road.moderation.api;

import java.text.Normalizer;
import java.util.Optional;
import java.util.regex.Pattern;

public enum TextPolicy {
  SINGLE_LINE,
  MULTILINE_LF;

  public static final int CODE_POINT_LIMIT_MULTIPLIER = 10;
  public static final int MAX_CODE_POINTS_PER_GRAPHEME = 32;
  private static final Pattern GRAPHEME = Pattern.compile("\\X");

  public Optional<String> normalize(String raw, int maxGraphemes) {
    if (raw.codePoints().anyMatch(this::forbidden)) return Optional.empty();

    String text =
        Normalizer.normalize(raw, Normalizer.Form.NFC).strip().replaceAll("\n{3,}", "\n\n");
    if (text.codePointCount(0, text.length()) > (long) maxGraphemes * CODE_POINT_LIMIT_MULTIPLIER) {
      return Optional.empty();
    }
    var graphemes = GRAPHEME.matcher(text);
    int count = 0;
    while (graphemes.find()) {
      count++;
      if (count > maxGraphemes
          || text.codePointCount(graphemes.start(), graphemes.end())
              > MAX_CODE_POINTS_PER_GRAPHEME) {
        return Optional.empty();
      }
    }
    return Optional.of(text);
  }

  private boolean forbidden(int cp) {
    if (cp == '\n') return this == SINGLE_LINE;
    return switch (Character.getType(cp)) {
      case Character.CONTROL,
          Character.SURROGATE,
          Character.LINE_SEPARATOR,
          Character.PARAGRAPH_SEPARATOR ->
          true;
      case Character.FORMAT ->
          cp == 0x061C
              || cp == 0x200B
              || cp == 0x200E
              || cp == 0x200F
              || (cp >= 0x202A && cp <= 0x202E)
              || cp == 0x2060
              || (cp >= 0x2066 && cp <= 0x2069)
              || cp == 0xFEFF;
      default -> false;
    };
  }
}
