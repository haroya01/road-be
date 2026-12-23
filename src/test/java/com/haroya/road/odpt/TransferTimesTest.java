package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TransferTimesTest {
  @Test
  void measuredAndEstimatedChangesAreReadEitherWay() {
    assertThat(TransferTimes.seconds("s004227", "655f3e84e3", "bb8f2f1e4c")).isEqualTo(240);
    assertThat(TransferTimes.seconds("s004227", "bb8f2f1e4c", "655f3e84e3")).isEqualTo(240);
    assertThat(TransferTimes.seconds("s004227", "655f3e84e3", "655f3e84e3")).isEqualTo(300);
    assertThat(TransferTimes.seconds("nowhere", "655f3e84e3", "bb8f2f1e4c")).isEqualTo(600);
  }
}
