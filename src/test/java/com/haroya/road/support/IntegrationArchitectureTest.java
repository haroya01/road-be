package com.haroya.road.support;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.haroya.road.RoadApplication;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import io.queryaudit.core.contract.QueryContractScope;
import org.testcontainers.containers.Container;

@AnalyzeClasses(packagesOf = RoadApplication.class)
class IntegrationArchitectureTest {
  @ArchTest
  static final ArchRule containersBelongToSupport =
      noClasses()
          .that()
          .resideOutsideOfPackage("com.haroya.road.support..")
          .should()
          .dependOnClassesThat()
          .areAssignableTo(Container.class);

  @ArchTest
  static final ArchRule capturesMustVerifyContracts =
      noClasses()
          .that()
          .resideOutsideOfPackage("com.haroya.road.support..")
          .should()
          .dependOnClassesThat()
          .haveFullyQualifiedName(QueryContractScope.class.getName());
}
