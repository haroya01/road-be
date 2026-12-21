package com.haroya.road.architecture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FlywayHistoryTest {
  private static final String DIRECTORY = "src/main/resources/db/migration";
  private static final Pattern NAME = Pattern.compile("V([0-9]+)__[^\\s/]+\\.sql");
  private static final String FIRST = "V1__devices.sql";
  private static final String SECOND = "V2__flag_create.sql";
  private static final byte[] SQL = {1, 2, 10};
  private static final String ZERO_SHA = "0".repeat(40);

  @Test
  @DisplayName(
      "Keep Flyway versions consecutive and files unchanged (git fetch origin main or set MIGRATION_BASE)")
  void keepFlywayHistoryIntact() throws IOException, InterruptedException {
    var ref = baseRef(System.getenv());
    check(ref.isPresent() ? committedFiles(ref.get()) : Map.of(), workingFiles());
  }

  @Test
  void allowsOnlyAppendingNewVersionsInNumericOrder() {
    var current = new HashMap<String, byte[]>();
    current.put(FIRST, SQL.clone());
    for (int version = 10; version >= 2; version--) {
      current.put("V" + version + "__flag_change.sql", SQL);
    }
    check(Map.of(FIRST, SQL), current);
  }

  @ParameterizedTest
  @ValueSource(strings = {"V1__flag_create.sql", "V01__flag_create.sql"})
  void rejectsDuplicateIntegerVersions(String duplicate) {
    assertThatThrownBy(() -> check(Map.of(), Map.of(FIRST, SQL, duplicate, SQL)))
        .isInstanceOf(AssertionError.class)
        .hasMessageContainingAll("Duplicate", FIRST, duplicate);
  }

  @Test
  void startsAtOneEvenWithoutHistory() {
    check(Map.of(), Map.of(FIRST, SQL));
    assertThatThrownBy(() -> check(Map.of(), Map.of(SECOND, SQL)))
        .hasMessageContainingAll("V1", SECOND);
    assertThatThrownBy(() -> check(Map.of(), Map.of("V0__init.sql", SQL)))
        .hasMessageContainingAll("V1", "V0__init.sql");
    assertThatThrownBy(() -> check(Map.of(), Map.of())).hasMessageContaining("V1");
  }

  @Test
  void rejectsGapsIncludingTemporaryVersions() {
    String later = "V900__note_create.sql";
    assertThatThrownBy(() -> check(Map.of(FIRST, SQL), Map.of(FIRST, SQL, later, SQL)))
        .hasMessageContainingAll("V2", later);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "v2__bad.sql",
        "V2_bad.sql",
        "V2__.sql",
        "V2.1__bad.sql",
        "V2__bad.txt",
        "bad.sql"
      })
  void rejectsMalformedNamesInsteadOfFilteringThemOut(String name) {
    assertThatThrownBy(() -> check(Map.of(), Map.of(FIRST, SQL, name, SQL)))
        .isInstanceOf(AssertionError.class)
        .hasMessageContainingAll("V<number>__", name);
  }

  @Test
  void rejectsEvenALineEndingChange() {
    assertThatThrownBy(() -> check(Map.of(FIRST, SQL), Map.of(FIRST, new byte[] {1, 2, 13, 10})))
        .hasMessageContainingAll("Modified", FIRST);
  }

  @Test
  void rejectsDeletionOfTheLastVersion() {
    assertThatThrownBy(() -> check(Map.of(FIRST, SQL, SECOND, SQL), Map.of(FIRST, SQL)))
        .hasMessageContainingAll("Deleted", SECOND);
  }

  @Test
  void rejectsRenamesEvenWithIdenticalBytes() {
    assertThatThrownBy(() -> check(Map.of(FIRST, SQL), Map.of("V1__renamed.sql", SQL)))
        .hasMessageContainingAll("Deleted", FIRST);
  }

  @Test
  void defaultsOnlyLocalRunsToOriginMain() {
    assertThat(baseRef(Map.of())).contains("origin/main");
    assertThat(baseRef(Map.of("CI", "false"))).contains("origin/main");
    assertThat(baseRef(Map.of("MIGRATION_BASE", "HEAD"))).contains("HEAD");
    assertThatThrownBy(() -> baseRef(Map.of("MIGRATION_BASE", " ")))
        .hasMessageContaining("MIGRATION_BASE");
  }

  @ParameterizedTest
  @ValueSource(strings = {"true", "1"})
  void ciRequiresAnExplicitBase(String ci) {
    assertThatThrownBy(() -> baseRef(Map.of("CI", ci))).hasMessageContaining("MIGRATION_BASE");
  }

  @Test
  void onlyAnInitialPushCanUseEmptyHistory() {
    assertThat(baseRef(Map.of("GITHUB_EVENT_NAME", "push", "MIGRATION_BASE", ZERO_SHA))).isEmpty();
    assertThatThrownBy(
            () -> baseRef(Map.of("GITHUB_EVENT_NAME", "pull_request", "MIGRATION_BASE", ZERO_SHA)))
        .hasMessageContaining("MIGRATION_BASE");
  }

  @Test
  void unreadableBaseExplainsHowToFetchOrSetIt() {
    assertThatThrownBy(() -> committedFiles("invalid..ref"))
        .hasMessageContainingAll("invalid..ref", "git fetch", "MIGRATION_BASE");
  }

  private static void check(Map<String, byte[]> base, Map<String, byte[]> current) {
    base.forEach(
        (name, bytes) -> {
          byte[] file = current.get(name);
          assertThat(file).as("Deleted migration %s. Restore the original file", name).isNotNull();
          assertThat(Arrays.equals(bytes, file))
              .as("Modified migration %s. Restore it and add a new version", name)
              .isTrue();
        });

    var versions = new TreeMap<BigInteger, String>();
    for (String name : current.keySet()) {
      var match = NAME.matcher(name);
      assertThat(match.matches())
          .as("Expected V<number>__<description>.sql, found %s", name)
          .isTrue();
      var version = new BigInteger(match.group(1));
      String previous = versions.put(version, name);
      assertThat(previous).as("Duplicate V%s in %s and %s", version, previous, name).isNull();
    }
    assertThat(versions).as("Start migrations at V1").isNotEmpty();
    int expected = 1;
    for (var entry : versions.entrySet()) {
      assertThat(entry.getKey())
          .as("Expected V%d, found %s", expected, entry.getValue())
          .isEqualTo(BigInteger.valueOf(expected));
      expected++;
    }
  }

  private static Optional<String> baseRef(Map<String, String> env) {
    String ref = env.get("MIGRATION_BASE");
    String ci = env.get("CI");
    if (ref == null && (ci == null || "false".equalsIgnoreCase(ci))) {
      return Optional.of("origin/main");
    }
    assertThat(ref)
        .as("Set MIGRATION_BASE to the PR base or the previous main commit")
        .isNotBlank();
    if (ZERO_SHA.equals(ref)) {
      assertThat(env.get("GITHUB_EVENT_NAME"))
          .as("Only an initial push may use a zero MIGRATION_BASE")
          .isEqualTo("push");
      return Optional.empty();
    }
    return Optional.of(ref);
  }

  private static Map<String, byte[]> committedFiles(String ref)
      throws IOException, InterruptedException {
    String sha =
        new String(
                git(ref, "rev-parse", "--verify", "--quiet", "--end-of-options", ref + "^{commit}"),
                StandardCharsets.UTF_8)
            .strip();
    String paths =
        new String(
            git(ref, "ls-tree", "-rz", "--name-only", sha, "--", DIRECTORY),
            StandardCharsets.UTF_8);
    var files = new HashMap<String, byte[]>();
    for (String path : paths.split("\0")) {
      if (!path.isEmpty()) {
        files.put(path.substring(DIRECTORY.length() + 1), git(ref, "show", sha + ":" + path));
      }
    }
    return files;
  }

  private static byte[] git(String ref, String... args) throws IOException, InterruptedException {
    var command = new ProcessBuilder("git").redirectError(ProcessBuilder.Redirect.INHERIT);
    command.command().addAll(List.of(args));
    var process = command.start();
    byte[] output;
    try (var stdout = process.getInputStream()) {
      output = stdout.readAllBytes();
    }
    assertThat(process.waitFor())
        .as(
            "Cannot read migration history at %s. Run git fetch origin main or set MIGRATION_BASE to a fetched commit",
            ref)
        .isZero();
    return output;
  }

  private static Map<String, byte[]> workingFiles() throws IOException {
    var files = new HashMap<String, byte[]>();
    try (var paths = Files.list(Path.of(DIRECTORY))) {
      for (Path path : paths.toList()) {
        assertThat(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            .as("Expected migration file %s", path)
            .isTrue();
        files.put(path.getFileName().toString(), Files.readAllBytes(path));
      }
    }
    return files;
  }
}
