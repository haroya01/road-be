package com.haroya.road.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

class LoggingRulesTest {
  @Test
  void loggingIsRestrictedToApprovedClasses() {
    var importer = new ClassFileImporter();
    LoggingRules.output.check(importer.importPackages("examples.good"));
    var report =
        LoggingRules.output
            .evaluate(importer.importPackages("examples.bad.common.logging"))
            .getFailureReport()
            .toString();
    assertThat(report)
        .contains(
            "slf(",
            "wrap(",
            "loggerReference(",
            "streams(",
            "mdc(",
            "back(",
            "jul(",
            "jdk(",
            "factory(",
            "commons(",
            "log4j(",
            "stack(",
            "reference(",
            "stdout(",
            "stderr(",
            "setOut",
            "setErr",
            "console(",
            "descriptor(");
  }

  @Test
  void loggingApiIsClosed() {
    var importer = new ClassFileImporter();
    LoggingRules.inputs.check(importer.importPackages("examples.good.common.logging"));
    var report =
        LoggingRules.inputs
            .evaluate(importer.importPackages("examples.bad.common.logging"))
            .getFailureReport()
            .toString();
    assertThat(report)
        .contains("BadEvent.<init>", "object(", "nested(", "args(", "dto(", "error(", "number(");
  }
}
