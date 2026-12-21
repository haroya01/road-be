package com.haroya.road.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.queryaudit.core.regression.ContractFiles;
import io.queryaudit.core.regression.QueryCountBaseline;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QueryContractFilesTest {
  private static final String ENTRY = "@junit | device-register | 0 | 1 | 0 | 0 | 1\n";

  @Test
  void contractsAreFlatAndSqlBelongsToARegisteredScope() throws IOException {
    check(Path.of("src/test/resources/query-contracts"));
  }

  @Test
  void rejectsNestedDirectories(@TempDir Path dir) throws IOException {
    Files.createDirectory(dir.resolve("nested"));
    assertThatThrownBy(() -> check(dir)).hasMessageContaining("nested");
  }

  @Test
  void rejectsDuplicateIdsWithinOneFile(@TempDir Path dir) throws IOException {
    Files.writeString(dir.resolve("one.contracts"), ENTRY.repeat(2));
    assertThatThrownBy(() -> check(dir)).hasMessageContaining("device-register");
  }

  @Test
  void rejectsDuplicateIdsAcrossFiles(@TempDir Path dir) throws IOException {
    Files.writeString(dir.resolve("one.contracts"), ENTRY);
    Files.writeString(dir.resolve("two.contracts"), ENTRY);
    assertThatThrownBy(() -> check(dir)).hasMessageContaining("device-register");
  }

  @Test
  void rejectsOrphanSql(@TempDir Path dir) throws IOException {
    Files.writeString(dir.resolve("one.contracts"), ENTRY);
    Files.createFile(dir.resolve("device-register-extra.sql"));
    assertThatThrownBy(() -> check(dir)).hasMessageContaining("device-register-extra");
  }

  private static void check(Path dir) throws IOException {
    var contracts = ContractFiles.load(dir).contracts();
    try (var paths = Files.list(dir)) {
      for (Path path : paths.toList()) {
        assertThat(path).isRegularFile();
        String name = path.getFileName().toString();
        if (name.endsWith(".sql")) {
          String id = name.substring(0, name.length() - 4);
          assertThat(contracts).as(name).containsKey(QueryCountBaseline.key(id));
        }
      }
    }
  }
}
