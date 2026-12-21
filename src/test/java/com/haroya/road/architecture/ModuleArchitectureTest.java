package com.haroya.road.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.haroya.road.RoadApplication;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@AnalyzeClasses(
    packagesOf = RoadApplication.class,
    importOptions = ImportOption.DoNotIncludeTests.class)
class ModuleArchitectureTest {
  private static final String ROOT = RoadApplication.class.getPackageName();

  @ArchTest static final ArchRule allowedDependencies = ModuleRules.allowedDependencies;
  @ArchTest static final ArchRule exposedPackages = ModuleRules.exposedPackages;
  @ArchTest static final ArchRule noModuleCycles = ModuleRules.noCycles;
  @ArchTest static final ArchRule adviceOnlyInCommon = CodeRules.advice(ROOT);
  @ArchTest static final ArchRule injectClockOutsideConfig = CodeRules.clock(ROOT);
  @ArchTest static final ArchRule noDirectSql = CodeRules.noDirectSql;

  @ArchTest
  static void declareEachFeatureInItsRootPackageInfo(JavaClasses classes) {
    assertThat(new ModuleRules(ROOT, classes).declarationErrors()).isEmpty();
  }

  @ArchTest
  static void keepEntitiesRepositoriesAndPagesOutOfPublicApi(JavaClasses classes) {
    assertThat(new ModuleRules(ROOT, classes).signatureErrors()).isEmpty();
  }

  @ArchTest
  static void mapOnlyTablesOwnedByTheDeclaringModule(JavaClasses classes) {
    assertThat(new ModuleRules(ROOT, classes).tables().mappingErrors()).isEmpty();
  }

  @ArchTest
  static void declareOneOwnerForEveryCreatedOrAlteredTable(JavaClasses classes) throws IOException {
    var tables = new ModuleRules(ROOT, classes).tables();
    try (var paths = Files.walk(Path.of("src/main/resources/db/migration"))) {
      for (var file : paths.filter(p -> p.toString().endsWith(".sql")).sorted().toList()) {
        assertThat(tables.migrationErrors(file.toString(), Files.readString(file))).isEmpty();
      }
    }
  }

  @ArchTest
  static void testsUseOtherModulesThroughApiOrFixturesOnly(JavaClasses classes) {
    var tests =
        new ClassFileImporter()
            .withImportOption(new ImportOption.OnlyIncludeTests())
            .importPackages(ROOT);
    assertThat(new ModuleRules(ROOT, classes).testDependencyErrors(tests)).isEmpty();
  }
}
