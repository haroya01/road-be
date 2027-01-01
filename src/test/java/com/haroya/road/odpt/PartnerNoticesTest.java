package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class PartnerNoticesTest {
  private static final String ODAWARA = "655f3e84e3";
  private static final String TOLD = "12時34分頃、小田急小田原線 和泉多摩川～登戸駅間で架線に支障物のため、ダイヤが乱れています。";
  private static final Instant AT = Instant.parse("2027-01-01T06:08:00Z");
  private PartnerNotices partners;

  @BeforeEach
  void load() throws IOException {
    var operators =
        Operator.select(JsonMapper.builder().build(), "TokyoMetro,Tokyu,Keio,Odakyu,Sotetsu", "");
    partners = new PartnerNotices(operators, new StationIndex(operators));
  }

  private static OdptRelay.Notice notice(String line, String text) {
    return new OdptRelay.Notice(
        "TokyoMetro",
        line,
        text,
        "ダイヤ乱れ",
        AT,
        "odpt.Railway:TokyoMetro." + line,
        "架線に支障物",
        null,
        null,
        null,
        null,
        null,
        AT,
        AT.plusSeconds(300),
        AT.plusSeconds(300));
  }

  @Test
  void placedDisruptionIsToldOnceOnTheLineItHappenedOn() {
    String text = TOLD + " この影響で小田急小田原線との直通運転を中止しています。";
    var given = List.of(notice("Chiyoda", text), notice("Hanzomon", text));

    var items = partners.with(given);

    assertThat(items).startsWith(given.toArray(OdptRelay.Notice[]::new)).hasSize(3);
    assertThat(items.getLast())
        .isEqualTo(
            new OdptRelay.Notice(
                "TokyoMetro",
                ODAWARA,
                TOLD,
                "ダイヤ乱れ",
                AT,
                null,
                "架線に支障物",
                null,
                "s004105",
                "s004130",
                null,
                null,
                AT,
                AT.plusSeconds(300),
                AT.plusSeconds(300)));
  }

  @Test
  void oneStationHasNoStretch() {
    var items = partners.with(List.of(notice("Chiyoda", "小田急小田原線 登戸駅で人身事故のため、ダイヤが乱れています。")));

    assertThat(items.getLast().line()).isEqualTo(ODAWARA);
    assertThat(items.getLast().stationFrom()).isEqualTo("s004130");
    assertThat(items.getLast().stationTo()).isNull();
  }

  @Test
  void nameThatAlreadyCarriesItsOwnerIsNotDoubled() {
    var items = partners.with(List.of(notice("Hanzomon", "相鉄本線 横浜～二俣川駅間で人身事故のため、ダイヤが乱れています。")));

    assertThat(items.getLast().line()).isEqualTo("effe5c7ccf");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "強風のため、折返し運転を行っています。 只今、東京メトロ線、ＪＲ線、小田急線に振替輸送を実施しています。",
        "小田急小田原線 和泉多摩川～登戸駅間で架線に支障物のため、直通運転を中止しています。",
        "小田急小田原線 和泉多摩川～渋谷駅間で架線に支障物のため、ダイヤが乱れています。",
        "小田急小田原線 渋谷駅で人身事故のため、ダイヤが乱れています。",
        "小田急小田原線 和泉多摩川～登戸駅間で発生した事故は解消しました。 強風のため、ダイヤが乱れています。",
        "小田急小田原線 和泉多摩川～登戸駅間で人身事故のため、ダイヤが乱れていましたが、平常運転に戻りました。",
        "新小田急小田原線 和泉多摩川～登戸駅間で架線に支障物のため、ダイヤが乱れています。",
        "京王線 明大前～調布駅間で人身事故のため、ダイヤが乱れています。"
      })
  void otherMentionsStayWhereTheyWereTold(String text) {
    var given = List.of(notice("Chiyoda", text));

    assertThat(partners.with(given)).isEqualTo(given);
  }
}
