package com.haroya.road.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TestSelectionTest {
  private static final Map<String, Set<String>> GRAPH =
      Map.of(
          "device",
          Set.of(),
          "record",
          Set.of("device"),
          "note",
          Set.of("record"),
          "flag",
          Set.of());

  @ParameterizedTest
  @ValueSource(
      strings = {
        "src/main/java/com/haroya/road/record/Records.java",
        "src/test/java/com/haroya/road/record/fixture/RecordFixture.java",
        "src/test/java/com/haroya/road/record/RecordApiTest.java",
        "src/test/resources/query-contracts/record-put.contracts",
        "src/test/resources/query-contracts/record-put-first.sql"
      })
  void includesOwnerAndItsConsumers(String path) {
    var selection = TestSelection.select(GRAPH, List.of(path));
    assertThat(selection.patterns())
        .contains("com.haroya.road.record.*", "com.haroya.road.note.*")
        .doesNotContain("com.haroya.road.device.*");
    assertThat(selection.reason()).contains("record", "note");
  }

  @Test
  void includesTransitiveConsumersAndAlwaysRunsHistoryAndArchitecture() {
    var selection =
        TestSelection.select(GRAPH, List.of("src/test/java/com/haroya/road/device/fixture/F.java"));
    assertThat(selection.patterns())
        .contains(
            "com.haroya.road.device.*",
            "com.haroya.road.record.*",
            "com.haroya.road.note.*",
            "com.haroya.road.architecture.*",
            "com.haroya.road.support.*",
            "com.haroya.road.RoadApplicationTest")
        .doesNotContain("com.haroya.road.flag.*");
    assertThat(selection.missed("com.haroya.road.flag.FlagTest")).isTrue();
    assertThat(selection.missed("com.haroya.road.note.api.NoteTest$Nested")).isFalse();
    assertThat(selection.missed("com.haroya.road.architecture.FlywayHistoryTest")).isFalse();
    assertThat(selection.missed("com.haroya.road.RoadApplicationTest")).isFalse();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "src/main/java/com/haroya/road/common/X.java",
        "src/test/java/com/haroya/road/support/X.java",
        "src/test/java/com/haroya/road/architecture/Y.java",
        "src/test/java/examples/record/Test.java",
        "src/main/resources/db/migration/V1__x.sql",
        "src/main/resources/application.yml",
        "build.gradle",
        ".github/workflows/ci.yml",
        "src/test/resources/query-contracts/record-x.json",
        "src/test/resources/query-contracts/record-folder/test.sql",
        "src/test/resources/query-contracts/devices.contracts",
        "src/main/java/com/haroya/road/unknown/F.java"
      })
  void oneUnmappedChangeSelectsAll(String path) {
    var selection =
        TestSelection.select(
            GRAPH, List.of("src/test/resources/query-contracts/record-a.sql", path));
    assertThat(selection.patterns()).isEmpty();
    assertThat(selection.reason()).contains(path);
    assertThat(selection.missed("com.haroya.road.flag.FlagTest")).isFalse();
  }

  @Test
  void noChangesStillRunsChecks() {
    assertThat(TestSelection.select(GRAPH, List.of()).patterns())
        .contains("com.haroya.road.architecture.*");
  }

  @Test
  void includesDeletedStagedModifiedAndUntrackedFiles(@TempDir Path dir) throws Exception {
    git(dir, "init", "-q");
    var tracked = Files.writeString(dir.resolve("deleted.sql"), "sql");
    var modified = Files.writeString(dir.resolve("file.java"), "one");
    git(dir, "add", ".");
    String base = git(dir, "write-tree");
    Files.delete(tracked);
    Files.writeString(modified, "two");
    Files.writeString(dir.resolve("new file.java"), "new");
    Files.writeString(dir.resolve("added.java"), "added");
    git(dir, "add", "added.java");
    assertThat(TestSelection.changed(dir, base))
        .containsExactlyInAnyOrder("deleted.sql", "file.java", "new file.java", "added.java");
  }

  private static String git(Path dir, String... args) throws IOException, InterruptedException {
    var builder = new ProcessBuilder("git").directory(dir.toFile());
    builder.command().addAll(List.of(args));
    var process = builder.start();
    String result = new String(process.getInputStream().readAllBytes()).strip();
    assertThat(process.waitFor()).isZero();
    return result;
  }
}
