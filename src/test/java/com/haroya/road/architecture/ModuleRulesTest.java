package com.haroya.road.architecture;

import static com.tngtech.archunit.base.DescribedPredicate.describe;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import examples.Migrations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ModuleRulesTest {
  private static final JavaClasses good = new ClassFileImporter().importPackages("examples.good");
  private static final JavaClasses bad = new ClassFileImporter().importPackages("examples.bad");
  private static final JavaClasses valid =
      good.that(describe("production", c -> !c.getSimpleName().endsWith("Example")));
  private static final JavaClasses invalid =
      bad.that(describe("distinct module roots", c -> !c.getPackageName().endsWith(".duplicate")));
  private static final ModuleRules shop = new ModuleRules("examples.good", valid);
  private static final ModuleRules broken = new ModuleRules("examples.bad", invalid);

  @Test
  void eachFeatureNeedsOneMatchingRootDeclarationAndKnownDependencyNames() {
    assertThat(shop.declarationErrors()).isEmpty();
    assertThat(new ModuleRules("examples.bad", bad).declarationErrors())
        .anyMatch(message -> message.contains("unowned.package-info"))
        .anyMatch(message -> message.contains("Misplaced"))
        .anyMatch(message -> message.contains("Duplicate @RoadModule name seller"))
        .anyMatch(
            message ->
                message.contains("stranger.allowedDependencies") && message.contains("missing"));
  }

  @Test
  void sharedPackagesCannotBypassFeatureVisibility() {
    assertThat(shop.declarationErrors()).isEmpty();
    assertThat(broken.declarationErrors())
        .anySatisfy(error -> assertThat(error).contains("Shared", "Item"));
  }

  @Test
  void allowedDependenciesCannotFormACycleEvenBeforeTypesAreReferenced() {
    var declarations =
        invalid.that(describe("package declarations", c -> c.getName().endsWith(".package-info")));
    assertThat(shop.declarationErrors()).isEmpty();
    assertThat(new ModuleRules("examples.bad", declarations).declarationErrors())
        .anySatisfy(error -> assertThat(error).contains("cycle", "buyer", "seller"));
  }

  @Test
  void onlyDeclaredModulesMayBeReferenced() {
    check(ModuleRules.allowedDependencies, "Stranger", "Catalog");
  }

  @Test
  void declaredDependencyDoesNotExposeInternalTypes() {
    check(ModuleRules.exposedPackages, "Buyer", "Item", "Hidden");
  }

  @Test
  void dependenciesCannotCycleBetweenModules() {
    check(ModuleRules.noCycles, "buyer", "seller");
  }

  @Test
  void exposedSignaturesExcludeEntitiesRepositoriesAndPagesEvenInsideGenerics() {
    assertThat(broken.signatureErrors())
        .anySatisfy(error -> assertThat(error).contains("Catalog.list", "seller.Item"))
        .anySatisfy(error -> assertThat(error).contains("Catalog.save", "seller.Item"))
        .anySatisfy(error -> assertThat(error).contains("Catalog.<init>", "Items"))
        .anySatisfy(error -> assertThat(error).contains("Catalog.page", "domain.Page"))
        .anySatisfy(error -> assertThat(error).contains("Buyer exposes"));
  }

  @Test
  void publicDtosAndInternalPersistenceTypesAreAllowed() {
    assertThat(shop.signatureErrors()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "Catalog.manager(), jakarta.persistence.EntityManager",
    "Catalog.lock, jakarta.persistence.LockModeType",
    "Catalog.<init>, jakarta.persistence.EntityManagerFactory",
    "Catalog.queries, jakarta.persistence.Query",
    "Filter.predicates(), jakarta.persistence.criteria.Predicate"
  })
  void exposedSignaturesExcludePersistenceTypes(String location, String type) {
    assertThat(broken.signatureErrors())
        .anySatisfy(error -> assertThat(error).contains(location, " exposes " + type + "."));
  }

  @Test
  void entityMappingsMustBelongToTheirOwnModuleIncludingImplicitTableNames() {
    assertThat(shop.tables().mappingErrors()).isEmpty();
    var withoutDuplicate =
        invalid.that(describe("unique tables", c -> !c.getPackageName().endsWith(".stranger")));
    assertThat(
            new ModuleRules("examples.bad", withoutDuplicate).tables().mappingErrors().toString())
        .contains("Buyer", "items", "seller", "Unregistered", "unregistered");
  }

  @Test
  void twoModulesCannotClaimTheSameTable() {
    assertThatThrownBy(broken::tables)
        .isInstanceOf(AssertionError.class)
        .hasMessageContainingAll("orders", "buyer", "stranger");
  }

  @Test
  void migrationTargetsNeedOwnersButForeignKeysCommentsAndStringsAreNotTargets() {
    var tables = shop.tables();
    assertThat(tables.migrationErrors("owned.sql", Migrations.OWNED)).isEmpty();
    assertThat(tables.migrationErrors("bad.sql", Migrations.UNOWNED).toString())
        .contains("bad.sql", "missing_create", "missing_alter");
  }

  @Test
  void longStringLiteralsDoNotHideSubsequentDdl() {
    var tables = shop.tables();
    assertThat(tables.migrationErrors("seed.sql", Migrations.LONG_INSERT + Migrations.OWNED))
        .isEmpty();
    assertThat(tables.migrationErrors("seed.sql", Migrations.LONG_INSERT + Migrations.UNOWNED))
        .hasSize(2)
        .anyMatch(error -> error.contains("missing_create"))
        .anyMatch(error -> error.contains("missing_alter"));
  }

  @Test
  void adviceBelongsInCommon() {
    CodeRules.advice("examples.good").check(valid);
    assertThatThrownBy(() -> CodeRules.advice("examples.bad").check(invalid))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("Violations");
  }

  @Test
  void onlyConfigMayReadSystemTimeAndBusinessCodeUsesInjectedClock() {
    CodeRules.clock("examples.good").check(valid);
    assertThatThrownBy(() -> CodeRules.clock("examples.bad").check(invalid))
        .isInstanceOf(AssertionError.class)
        .hasMessageContainingAll(
            "Instant.now",
            "LocalDate.now",
            "LocalDateTime.now",
            "ZonedDateTime.now",
            "Clock.systemUTC",
            "currentTimeMillis",
            "OffsetDateTime.now");
  }

  @Test
  void useJpaInsteadOfDirectJdbcOrNativeQueries() {
    check(CodeRules.noDirectSql, "JdbcTemplate", "JdbcClient", "createNativeQuery", "nativeSql");
  }

  @Test
  void testsCanUseForeignFixturesButNotInternalsOrTestBaseClasses() {
    var tests =
        describe(
            "buyer tests and seller fixtures",
            (JavaClass c) ->
                c.getSimpleName().equals("BuyerExample")
                    || c.getPackageName().endsWith(".fixture"));
    assertThat(shop.testDependencyErrors(good.that(tests))).isEmpty();
    assertThat(broken.testDependencyErrors(bad.that(tests)))
        .anySatisfy(error -> assertThat(error).contains("BuyerExample", "seller.Item"))
        .anySatisfy(error -> assertThat(error).contains("BuyerExample", "SellerTestBase"));
  }

  private static void check(ArchRule rule, String... details) {
    rule.check(valid);
    assertThatThrownBy(() -> rule.check(invalid))
        .isInstanceOf(AssertionError.class)
        .hasMessageContainingAll(details);
  }
}
