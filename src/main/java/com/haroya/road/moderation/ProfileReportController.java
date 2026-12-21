package com.haroya.road.moderation;

import com.haroya.road.device.api.CurrentDevice;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
class ProfileReportController {
  private final ProfileReports reports;

  ProfileReportController(ProfileReports reports) {
    this.reports = reports;
  }

  record Request(String reason, JsonNode note) {
    String noteText() {
      if (note == null || note.isNull()) return "";
      if (!note.isString()) throw ModerationError.NOTE.badRequest();
      return note.asString();
    }

    @Override
    public String toString() {
      return "ProfileReportRequest";
    }
  }

  @PostMapping("/api/people/{mark}/reports")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void report(CurrentDevice device, @PathVariable String mark, @RequestBody Request request) {
    try {
      reports.submit(device, mark, request.reason(), request.noteText());
    } catch (DataIntegrityViolationException e) {
      if (!isDuplicate(e)) throw e;
    }
  }

  private static boolean isDuplicate(DataIntegrityViolationException e) {
    if (!(e.getCause() instanceof ConstraintViolationException violation)
        || violation.getErrorCode() != 1062) return false;
    String name = violation.getConstraintName();
    return "reports_reporter_kind_target".equals(name)
        || "reports.reports_reporter_kind_target".equals(name);
  }
}
