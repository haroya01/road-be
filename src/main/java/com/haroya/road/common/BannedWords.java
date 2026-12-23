package com.haroya.road.common;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.core.io.ClassPathResource;

public final class BannedWords {
  private static final Pattern KATAKANA = Pattern.compile("[ァ-ヶー]+");
  private static final String JAPANESE = "[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}ー]";
  private static final Pattern SPACED =
      Pattern.compile("(?<=" + JAPANESE + ")[\\s・*_.\\-]+(?=" + JAPANESE + ")");
  private static final Pattern WORDS = load();

  private BannedWords() {}

  public static void reject(String text) {
    if (found(text)) throw ApiException.badRequest("banned_words");
  }

  static boolean found(String text) {
    String folded = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    return WORDS.matcher(folded).find()
        || WORDS.matcher(SPACED.matcher(folded).replaceAll("")).find();
  }

  private static Pattern load() {
    try {
      return Pattern.compile(
          new ClassPathResource("banned-words.txt")
              .getContentAsString(StandardCharsets.UTF_8)
              .lines()
              .filter(line -> !line.isBlank() && !line.startsWith("#"))
              .map(BannedWords::bounded)
              .collect(Collectors.joining("|")));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String bounded(String word) {
    if (word.charAt(0) >= 'a' && word.charAt(0) <= 'z')
      return "(?<![a-z])(?:" + word + ")(?![a-z])";
    if (KATAKANA.matcher(word).matches()) return "(?<![ァ-ヶー])" + word + "(?![ァ-ヶー])";
    return "(?:" + word + ")";
  }
}
