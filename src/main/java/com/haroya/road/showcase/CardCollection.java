package com.haroya.road.showcase;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
record CardCollection(
    List<String> stations,
    boolean participating,
    boolean winterPublic,
    String featured,
    WinterScore winter) {
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record WinterScore(
      String eventId,
      int version,
      int count,
      Long participants,
      Integer topPercent,
      @JsonProperty("final") boolean finalized) {}

  record Standings(long participants, long higher) {
    Integer topPercent(int stations) {
      if (participants < 100 || stations < 5) return null;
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
