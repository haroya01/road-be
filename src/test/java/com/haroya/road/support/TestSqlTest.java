package com.haroya.road.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.source.tree.LiteralTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import io.queryaudit.core.parser.SqlParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;

class TestSqlTest {
  private static final Pattern FORBIDDEN =
      Pattern.compile("(?i)\\btruncate\\b|\\bforeign_key_checks\\b");

  private static final List<String> UNSAFE_EXAMPLES =
      List.of(
          "delete from devices",
          "DELETE FROM devices WHERE 1 = 1",
          "DELETE FROM devices WHERE TRUE",
          "DELETE FROM devices WHERE (1=1) LIMIT 10",
          "DeLeTe\nFROM `devices`; SELECT * FROM devices WHERE id = ?",
          "DELETE FROM devices /* where id = ? */",
          "DELETE d FROM devices d JOIN (SELECT id FROM devices WHERE id=?) t ON d.id=t.id",
          "TRUNCATE TABLE devices",
          "truncate devices",
          "SET @@session.FOREIGN_KEY_CHECKS = 0");

  @Test
  void testSourcesNeverClearSharedData() throws IOException {
    var compiler = ToolProvider.getSystemJavaCompiler();
    try (var paths = Files.walk(Path.of("src/test"));
        var files = compiler.getStandardFileManager(null, null, null)) {
      var sources = paths.filter(Files::isRegularFile).toList();
      var java = sources.stream().filter(path -> path.toString().endsWith(".java")).toList();
      var task =
          (JavacTask)
              compiler.getTask(
                  null, files, null, null, null, files.getJavaFileObjectsFromPaths(java));
      for (var unit : task.parse()) {
        var violations = new ArrayList<String>();
        new TreeScanner<Void, Void>() {
          @Override
          public Void visitLiteral(LiteralTree node, Void unused) {
            if (node.getValue() instanceof String sql && unsafe(sql)) violations.add(sql);
            return null;
          }
        }.scan(unit, null);
        String name = unit.getSourceFile().getName();
        if (Path.of(name).endsWith(Path.of("support", "TestSqlTest.java"))) {
          assertThat(violations).containsExactlyElementsOf(UNSAFE_EXAMPLES);
        } else {
          assertThat(violations).as(name).isEmpty();
        }
      }
      for (Path path : sources) {
        if (path.toString().endsWith(".sql")) {
          assertThat(unsafe(Files.readString(path))).as("%s", path).isFalse();
        }
      }
    }
  }

  @Test
  void permitsScopedCleanup() {
    assertThat(unsafe("DELETE FROM devices\nWHERE id = UUID_TO_BIN(?)")).isFalse();
  }

  private static boolean unsafe(String sql) {
    String cleaned = SqlParser.replaceStringLiterals(SqlParser.stripComments(sql));
    if (FORBIDDEN.matcher(cleaned).find()) return true;
    for (String statement : cleaned.split(";")) {
      String main = SqlParser.stripCtePrefix(statement);
      if (!SqlParser.isDeleteQuery(main)) continue;
      if (!SqlParser.hasOuterWhereClause(main)) return true;
      String condition = SqlParser.extractWhereBody(main);
      if (condition == null || condition.replaceAll("[\\s()]", "").matches("(?i)true|1|1=1"))
        return true;
    }
    return false;
  }
}
