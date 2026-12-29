package com.haroya.road.admin;

import static org.assertj.core.api.Assertions.*;

import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class AdminFormTest {
  private final MockHttpServletRequest request = new MockHttpServletRequest();
  private final Set<String> fields = Set.of("version", "reason");

  @Test
  void theControllerDecidesWhichFieldsAreRequired() {
    request.addParameter("version", "1");
    assertThatCode(() -> AdminForm.checkFields(request, fields)).doesNotThrowAnyException();
  }

  @Test
  void unknownFieldIsRejected() {
    request.addParameter("action", "hide");
    assertThatIllegalArgumentException().isThrownBy(() -> AdminForm.checkFields(request, fields));
  }

  @Test
  void repeatedFieldIsRejectedEvenWhenTheValuesAgree() {
    request.addParameter("version", "1", "1");
    assertThatIllegalArgumentException().isThrownBy(() -> AdminForm.checkFields(request, fields));
  }
}
