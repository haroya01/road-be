package com.haroya.road.moderation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import com.haroya.road.device.api.CurrentDevice;
import java.sql.SQLException;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import tools.jackson.databind.json.JsonMapper;

class ReportConflictTest {
  private final CurrentDevice device = new CurrentDevice(UUID.randomUUID(), "reporter", "self");
  private final ProfileReports reports = mock(ProfileReports.class);
  private final ProfileReportController controller = new ProfileReportController(reports);
  private final ProfileReportController.Request request =
      new ProfileReportController.Request(
          "spam", JsonMapper.builder().build().readTree("\"private-note\""));

  @Test
  void formattingTheRequestNeverRevealsTheNote() {
    assertThat(request.toString()).doesNotContain("private-note");
  }

  @ParameterizedTest
  @ValueSource(strings = {"reports_reporter_kind_target", "reports.reports_reporter_kind_target"})
  void recognizesOnlyReportDuplicates(String constraint) {
    submit(failure(constraint, 1062));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"PRIMARY", "reports_reporter_fk", "other.reports_reporter_kind_target"})
  void doesNotHideOtherConstraints(String constraint) {
    assertPropagated(failure(constraint, 1062));
  }

  @Test
  void doesNotHideOtherIntegrityFailures() {
    assertPropagated(failure("reports_reporter_kind_target", 1452));
    assertPropagated(new DataIntegrityViolationException("reports_reporter_kind_target"));
  }

  private void assertPropagated(DataIntegrityViolationException failure) {
    assertThatThrownBy(() -> submit(failure)).isSameAs(failure);
  }

  private void submit(DataIntegrityViolationException failure) {
    doThrow(failure).when(reports).submit(device, "target", "spam", "private-note");
    controller.report(device, "target", request);
  }

  private static DataIntegrityViolationException failure(String constraint, int code) {
    var cause = new SQLException("failed", "23000", code);
    return new DataIntegrityViolationException(
        "failed", new ConstraintViolationException("failed", cause, constraint));
  }
}
