package com.haroya.road.architecture;

import com.haroya.road.common.RoadModule;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.hibernate.boot.model.naming.Identifier;
import org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl;

final class TableOwnership {
  private static final PhysicalNamingStrategySnakeCaseImpl NAMING =
      new PhysicalNamingStrategySnakeCaseImpl();
  private static final Pattern COMMENTS_AND_STRINGS =
      Pattern.compile(
          "(?s)/\\*.*?\\*/|(?:--|#)[^\\r\\n]*|'(?:''|\\\\.|[^'\\\\])*+'|\"(?:\"\"|\\\\.|[^\"\\\\])*+\"");
  private static final String IDENTIFIER = "`(?:``|[^`])++`|[\\w$]+";
  private static final Pattern TABLE_TARGET =
      Pattern.compile(
          "(?i)\\b(?:CREATE\\s+(?:TEMPORARY\\s+)?TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?|ALTER\\s+TABLE\\s+)"
              + "(?:(?:%1$s)\\s*\\.\\s*)?(?<table>%1$s)".formatted(IDENTIFIER));

  private final Map<String, String> owners = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
  private final JavaClasses classes;

  TableOwnership(JavaClasses classes, Map<String, RoadModule> declarations) {
    this.classes = classes;
    declarations.forEach(
        (pkg, module) -> {
          for (String table : module.tables()) {
            String previous = owners.putIfAbsent(table, pkg);
            if (previous != null) {
              throw new AssertionError(
                  "Declare table "
                      + table
                      + " once in @RoadModule.tables. Found "
                      + previous
                      + " and "
                      + pkg);
            }
          }
        });
  }

  List<String> mappingErrors() {
    var errors = new ArrayList<String>();
    for (var type : classes) {
      if (!type.isAnnotatedWith(Table.class) && !type.isAnnotatedWith(Entity.class)) continue;
      String table = tableName(type);
      var owner = owners.get(table);
      if (owner == null) {
        errors.add("Declare table " + table + " for " + type.getName() + " in @RoadModule.tables");
      } else if (!type.getName().startsWith(owner + ".")) {
        errors.add(
            type.getName()
                + " maps "
                + table
                + " owned by "
                + owner
                + ". Map it only in its owning module");
      }
    }
    return errors;
  }

  private static String tableName(JavaClass type) {
    String logical =
        type.tryGetAnnotationOfType(Table.class)
            .map(Table::name)
            .filter(n -> !n.isBlank())
            .or(
                () ->
                    type.tryGetAnnotationOfType(Entity.class)
                        .map(Entity::name)
                        .filter(n -> !n.isBlank()))
            .orElse(type.getSimpleName());
    return NAMING.toPhysicalTableName(Identifier.toIdentifier(logical), null).getText();
  }

  List<String> migrationErrors(String file, String sql) {
    var errors = new ArrayList<String>();
    var targets = TABLE_TARGET.matcher(COMMENTS_AND_STRINGS.matcher(sql).replaceAll(" "));
    while (targets.find()) {
      String table = targets.group("table");
      if (table.startsWith("`")) {
        table = table.substring(1, table.length() - 1).replace("``", "`");
      }
      if (!owners.containsKey(table)) {
        errors.add(file + " targets " + table + ". Declare its owner in @RoadModule.tables");
      }
    }
    return errors;
  }
}
