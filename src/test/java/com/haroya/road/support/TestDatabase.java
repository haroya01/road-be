package com.haroya.road.support;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;
import org.testcontainers.mysql.MySQLContainer;

final class TestDatabase implements AutoCloseable {
  private static final Pattern NAME = Pattern.compile("road_([0-9]{13})_[a-f0-9]{32}");
  private final Connection owner;
  private final String name;

  private TestDatabase(Connection owner, String name) {
    this.owner = owner;
    this.name = name;
  }

  String name() {
    return name;
  }

  static TestDatabase create(MySQLContainer mysql, Instant now) throws SQLException {
    var owner = DriverManager.getConnection(mysql.getJdbcUrl(), "root", mysql.getPassword());
    try (var sql = owner.createStatement()) {
      sql.execute("SET SESSION wait_timeout = 31536000");
      try (var list = owner.createStatement();
          var databases = list.executeQuery("SHOW DATABASES")) {
        while (databases.next()) {
          String database = databases.getString(1);
          if (expired(database, now) && lock(sql, database)) drop(sql, database);
        }
      }
      String name =
          "road_" + now.toEpochMilli() + "_" + UUID.randomUUID().toString().replace("-", "");
      if (!lock(sql, name)) throw new SQLException("Cannot lock " + name);
      sql.execute("CREATE DATABASE " + name);
      sql.execute("GRANT ALL ON " + name + ".* TO 'test'@'%'");
      return new TestDatabase(owner, name);
    } catch (SQLException failure) {
      owner.close();
      throw failure;
    }
  }

  static boolean expired(String database, Instant now) {
    var match = NAME.matcher(database);
    return match.matches()
        && Long.parseLong(match.group(1)) < now.minus(Duration.ofDays(1)).toEpochMilli();
  }

  private static boolean lock(Statement sql, String name) throws SQLException {
    try (var rows = sql.executeQuery("SELECT GET_LOCK('" + name + "', 0)")) {
      return rows.next() && rows.getInt(1) == 1;
    }
  }

  private static void drop(Statement sql, String name) throws SQLException {
    sql.execute("REVOKE IF EXISTS ALL ON " + name + ".* FROM 'test'@'%'");
    sql.execute("DROP DATABASE IF EXISTS " + name);
  }

  @Override
  public void close() throws SQLException {
    try (owner;
        var sql = owner.createStatement()) {
      drop(sql, name);
    }
  }
}
