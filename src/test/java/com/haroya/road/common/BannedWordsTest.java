package com.haroya.road.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;

class BannedWordsTest {
  @ParameterizedTest
  @ValueSource(
      strings = {
        "死ね",
        "お前は死ねよ",
        "死 ね",
        "死・ね",
        "ぶっ殺すぞ",
        "電車に飛び込め",
        "外国人は出ていけ",
        "ガイジかよ",
        "ｶﾞｲｼﾞ",
        "このキチガイ",
        "レイプ",
        "ＦＵＣＫ",
        "fuckだ",
        "Fucking late",
        "씨발",
        "이 병신아",
        "傻逼"
      })
  void findsSevereWords(String text) {
    assertThat(BannedWords.found(text)).isTrue();
    assertThatThrownBy(() -> BannedWords.reject(text))
        .isInstanceOf(ApiException.class)
        .hasMessage("banned_words");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "必死ね",
        "必死。ねえ見て",
        "ここで死ねば本望",
        "眠くて死ねる",
        "ペットが死んでくれたわけではない",
        "閉まる直前の電車に飛び込めた",
        "外国人は帰れなくなった",
        "ぱちんこ屋の角",
        "パチンコ",
        "ワンマンコース",
        "ワン マンコース",
        "まんここうえん",
        "行きちがいの列車",
        "いきちがい",
        "天気違いすぎる",
        "天気違いますね",
        "ナガイジカン",
        "ガイジンさん",
        "グレイプとドレイプ",
        "郷土人形と粘土人形",
        "本土人気の観光地",
        "シナ海とシナリオ",
        "ばか混み、くそ寒い",
        "Scunthorpe",
        "spic and span",
        "시발역에서 앉아서",
        "시발 년도",
        "오늘 날씨 발표",
        "날씨발표",
        "발병 신고",
        "질병신고"
      })
  void leavesOrdinaryTextAlone(String text) {
    assertThat(BannedWords.found(text)).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"flag-stations.tsv", "line-names.tsv"})
  void allowsEveryStationAndLineName(String resource) throws Exception {
    String names = new ClassPathResource(resource).getContentAsString(StandardCharsets.UTF_8);
    assertThat(names.lines().filter(line -> !line.startsWith("#")))
        .hasSizeGreaterThan(500)
        .noneMatch(BannedWords::found);
  }

  @Test
  void skipsEmptyText() {
    assertThat(BannedWords.found("")).isFalse();
  }
}
