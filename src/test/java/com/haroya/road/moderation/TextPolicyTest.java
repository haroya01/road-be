package com.haroya.road.moderation;

import static com.haroya.road.moderation.api.TextPolicy.MULTILINE_LF;
import static com.haroya.road.moderation.api.TextPolicy.SINGLE_LINE;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TextPolicyTest {
  @Test
  void matchesOneHundredSwiftCharactersWithoutBreakingFamilyEmoji() {
    String family = "👨‍👩‍👧‍👦";
    String hundred = family.repeat(100);
    assertThat(MULTILINE_LF.normalize(hundred, 100)).contains(hundred);
    assertThat(MULTILINE_LF.normalize(hundred + family, 100)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "🇯🇵",
        "👍🏽",
        "👩🏽‍🚀",
        "👩🏾‍❤️‍💋‍👨🏿",
        "✈\ufe0f",
        "葛\udb40\udd00",
        "🏴\udb40\udc67\udb40\udc62\udb40\udc65\udb40\udc6e\udb40\udc67\udb40\udc7f"
      })
  void keepsOneSwiftCharacterIntact(String grapheme) {
    assertThat(SINGLE_LINE.normalize(grapheme, 1)).contains(grapheme);
    assertThat(SINGLE_LINE.normalize(grapheme.repeat(2), 1)).isEmpty();
  }

  @Test
  void preservesNonJoinersAndSeparatesAdjacentFlags() {
    String persian = "می\u200cروم";
    assertThat(SINGLE_LINE.normalize(persian, 5)).contains(persian);
    assertThat(SINGLE_LINE.normalize(persian, 4)).isEmpty();
    assertThat(SINGLE_LINE.normalize("🇯🇵🇰🇷", 2)).contains("🇯🇵🇰🇷");
    assertThat(SINGLE_LINE.normalize("🇯🇵🇰🇷", 1)).isEmpty();
  }

  @Test
  void countsGraphemesAfterNfcWithoutCompatibilityFolding() {
    assertThat(SINGLE_LINE.normalize("　\u1112\u1161\u11abか\u3099　", 2)).contains("한が");
    assertThat(SINGLE_LINE.normalize("한が", 2)).contains("한が");
    assertThat(SINGLE_LINE.normalize("か\u3099", 1)).contains("が");
    assertThat(SINGLE_LINE.normalize("が", 1)).contains("が");
    assertThat(SINGLE_LINE.normalize("Ａ", 1)).contains("Ａ");
    assertThat(SINGLE_LINE.normalize("　 ", 0)).contains("");
    assertThat(SINGLE_LINE.normalize("か\u3099👨‍👩‍👧‍👦👩🏽‍🚀🇰🇷👍🏽가", 5)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      ints = {
        0x061c, 0x200b, 0x200e, 0x200f, 0x202a, 0x202b, 0x202c, 0x202d, 0x202e, 0x2060, 0x2066,
        0x2067, 0x2068, 0x2069, 0xfeff
      })
  void rejectsHiddenDirectionAndSpacingControls(int cp) {
    String text = "ab" + Character.toString(cp) + "cd";
    assertThat(SINGLE_LINE.normalize(text, 10)).isEmpty();
    assertThat(MULTILINE_LF.normalize(text, 10)).isEmpty();
  }

  @Test
  void limitsTotalCodePointsAfterCompositionAndIndividualCombiningStacks() {
    String ten = "x" + "\u0301".repeat(9);
    assertThat(SINGLE_LINE.normalize(ten, 1)).contains(ten);
    assertThat(SINGLE_LINE.normalize(ten + "\u0301", 1)).isEmpty();
    assertThat(SINGLE_LINE.normalize("か\u3099" + "\u0301".repeat(9), 1))
        .contains("が" + "\u0301".repeat(9));
    String stack = "x" + "\u0301".repeat(31);
    assertThat(MULTILINE_LF.normalize(stack, 500)).contains(stack);
    assertThat(MULTILINE_LF.normalize(stack + "\u0301", 500)).isEmpty();
    assertThat(MULTILINE_LF.normalize("x" + "\u0301".repeat(500), 500)).isEmpty();
  }

  @Test
  void onlyMultilineAllowsLfAndRetainsAtMostOneBlankLine() {
    assertThat(SINGLE_LINE.normalize("text\n", 10)).isEmpty();
    assertThat(MULTILINE_LF.normalize("\na\n\n\nb\n", 4)).contains("a\n\nb");
    assertThat(MULTILINE_LF.normalize("a\nb", 2)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "\t", "\r", "\r\n", "\u0000", "\u007f", "\u009f", "\u2028", "\u2029", "\ud800", "\udfff"
      })
  void rejectsControlsOtherLineSeparatorsAndUnpairedSurrogates(String invalid) {
    assertThat(SINGLE_LINE.normalize(invalid, 10)).isEmpty();
    assertThat(MULTILINE_LF.normalize(invalid, 10)).isEmpty();
  }
}
