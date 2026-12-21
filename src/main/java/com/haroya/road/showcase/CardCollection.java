package com.haroya.road.showcase;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.haroya.road.showcase.api.PublicCards.WinterScore;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
record CardCollection(
    List<String> stations,
    boolean participating,
    boolean winterPublic,
    String featured,
    WinterScore winter) {
  record Standings(long participants, long higher) {
    Integer topPercent(int stations) {
      if (participants < 100 || stations < WinterEvent.MIN_STATIONS) return null;
      return (int) Math.clamp(Math.ceilDiv(higher * 100, participants), 1L, 99L);
    }
  }

  static CardCollection empty() {
    return new CardCollection(List.of(), false, false, null, null);
  }

  static CardCollection of(WinterEntry entry, Standings standings, boolean finalized) {
    var score =
        new WinterScore(
            WinterEvent.ID,
            WinterEvent.VERSION,
            entry.stations(),
            standings == null ? null : standings.participants(),
            standings == null ? null : standings.topPercent(entry.stations()),
            finalized);
    return new CardCollection(
        List.of(), entry.participating(), entry.winterPublic(), entry.featured(), score);
  }
}
