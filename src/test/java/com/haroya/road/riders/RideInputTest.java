package com.haroya.road.riders;

import static org.assertj.core.api.Assertions.*;

import com.haroya.road.common.ApiException;
import com.haroya.road.riders.Pieces.Grade;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class RideInputTest {
  @ParameterizedTest
  @CsvSource({"OBSERVED,observed_piece", "SURVEY,survey"})
  void invalidFieldsKeepTheRequestError(RideInput input, String code) {
    for (String day : new String[] {null, "", "weekend", "Weekday"})
      assertThatThrownBy(() -> input.dayKind(day))
          .isInstanceOf(ApiException.class)
          .hasMessage(code);
    for (var grade :
        new Grade[] {
          new Grade(null, "rider"), new Grade("普通", null), new Grade("普通", "other"),
          new Grade("", "rider"), new Grade(" 普通", "rider"), new Grade("普\n通", "pattern"),
          new Grade("𠮷".repeat(33), "rider")
        })
      assertThatThrownBy(() -> input.grade(grade.name(), grade.basis()))
          .isInstanceOf(ApiException.class)
          .hasMessage(code);
  }

  @ParameterizedTest
  @EnumSource(RideInput.class)
  void acceptsAbsentGradesAndCountsCodePoints(RideInput input) {
    assertThat(input.grade(null, null)).isEqualTo(new Grade("", ""));
    for (String basis : new String[] {"rider", "pattern"}) {
      String name = "𠮷".repeat(32);
      assertThat(input.grade(name, basis)).isEqualTo(new Grade(name, basis));
    }
  }

  @Test
  void theCollectedTimetableKeepsItsDayOrder() {
    assertThat(RideInput.dayOrder("weekday")).isZero();
    assertThat(RideInput.dayOrder("saturday")).isOne();
    assertThat(RideInput.dayOrder("holiday")).isEqualTo(2);
    assertThat(RideInput.dayOrder("unknown")).isEqualTo(-1);
  }
}
