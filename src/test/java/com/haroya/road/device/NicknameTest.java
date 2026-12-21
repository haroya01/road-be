package com.haroya.road.device;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haroya.road.common.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class NicknameTest {
  @Test
  void normalizesAfterRemovingFormatCharactersAndTrimsUnicodeWhitespace() {
    var name = new Nickname("　Ｅe\u200B\u0301  駅　");
    assertThat(name.value()).isEqualTo("Ｅé  駅");
    assertThat(name.key()).isEqualTo("eé  駅");
  }

  @Test
  void countsCodePointsAfterComposition() {
    String prefix = "🚃".repeat(11);
    assertThat(new Nickname(prefix + "か\u3099").value()).isEqualTo(prefix + "が");
    assertThatThrownBy(() -> new Nickname(prefix + "が🚃"))
        .isInstanceOf(ApiException.class)
        .hasMessage("nickname_length");
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "　 ", "\u200B", "1234567890123"})
  void rejectsInvalidLengths(String raw) {
    assertThatThrownBy(() -> new Nickname(raw))
        .isInstanceOf(ApiException.class)
        .hasMessage("nickname_length");
  }

  @ParameterizedTest
  @ValueSource(strings = {"a\nb", "\tname", "a\u0000b", "x\u007f", "a\u0085b"})
  void rejectsControlsEvenAtTheEdges(String raw) {
    assertThatThrownBy(() -> new Nickname(raw))
        .isInstanceOf(ApiException.class)
        .hasMessage("nickname_control");
  }

  @Test
  void rejectsUnpairedSurrogatesBeforeJdbcCanReplaceThem() {
    assertThatThrownBy(() -> new Nickname("a\ud800"))
        .isInstanceOf(ApiException.class)
        .hasMessage("body_unreadable");
  }
}
