package com.haroya.road.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.mysql.MySQLContainer;

@IntegrationTest
class TestDatabaseTest {
  @Test
  void serviceConnectionUsesTheMigratedDatabase(
      @Autowired MySQLContainer mysql, @Autowired JdbcTemplate jdbc) {
    assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class))
        .matches("road_[0-9]{13}_[a-f0-9]{32}")
        .isEqualTo(mysql.getDatabaseName());
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history", Long.class))
        .isPositive();
  }

  @Test
  void springDestroysTheDatabaseEvenWhenTheContainerIsReused(
      @Autowired ConfigurableApplicationContext context) {
    var mysql = context.getBeanFactory().getBeanDefinition("mysql");
    assertThat(mysql.getDestroyMethodName()).isEqualTo("stop");
  }

  @Test
  void usesSmallInMemoryBuffers(@Autowired JdbcTemplate jdbc) {
    assertThat(jdbc.queryForObject("SELECT @@performance_schema", Integer.class)).isZero();
    assertThat(jdbc.queryForObject("SELECT @@innodb_buffer_pool_size", Long.class))
        .isEqualTo(32L * 1024 * 1024);
    assertThat(jdbc.queryForObject("SELECT @@innodb_doublewrite", String.class)).isEqualTo("OFF");
  }

  @Test
  void reuseRequiresLocalOptIn() {
    assertThat(TestMySQL.reuse(Map.of(), false)).isFalse();
    assertThat(TestMySQL.reuse(Map.of(), true)).isTrue();
    assertThat(TestMySQL.reuse(Map.of("CI", "false"), true)).isTrue();
    assertThat(TestMySQL.reuse(Map.of("CI", "true"), true)).isFalse();
    assertThat(TestMySQL.reuse(Map.of("CI", "1"), true)).isFalse();
  }

  @Test
  void expiresOnlyRecognizedNamesOlderThanOneDay() {
    Instant now = Instant.now();
    long cutoff = now.minus(Duration.ofDays(1)).toEpochMilli();
    String suffix = "_" + UUID.randomUUID().toString().replace("-", "");
    assertThat(TestDatabase.expired("road_" + (cutoff - 1) + suffix, now)).isTrue();
    assertThat(TestDatabase.expired("road_" + cutoff + suffix, now)).isFalse();
    assertThat(TestDatabase.expired("road_" + (cutoff + 1) + suffix, now)).isFalse();
    assertThat(TestDatabase.expired("road_1000000000000_legacy", now)).isFalse();
    assertThat(TestDatabase.expired("other_1000000000000" + suffix, now)).isFalse();
    assertThat(TestDatabase.expired("road_1000000000000" + suffix + "x", now)).isFalse();
  }

  @Test
  void startupKeepsAnOldLiveOwnerAndDropsOnlyAnAbandonedDatabase(@Autowired MySQLContainer mysql)
      throws SQLException {
    var now = Instant.now();
    var old = now.minus(Duration.ofDays(2));
    String suffix = UUID.randomUUID().toString().replace("-", "");
    String stale = "road_" + old.toEpochMilli() + "_" + suffix;
    String recent = "road_" + now.toEpochMilli() + "_" + suffix;
    try (var admin = DriverManager.getConnection(mysql.getJdbcUrl(), "root", mysql.getPassword());
        var sql = admin.createStatement()) {
      String live;
      String next;
      try (var owner = TestDatabase.create(mysql, old)) {
        live = owner.name();
        sql.execute("CREATE DATABASE " + stale);
        sql.execute("CREATE DATABASE " + recent);
        try (var other = TestDatabase.create(mysql, now)) {
          next = other.name();
          assertThat(exists(sql, stale)).isFalse();
          assertThat(exists(sql, recent)).isTrue();
          assertThat(exists(sql, live)).isTrue();
          assertThat(exists(sql, next)).isTrue();
        }
        assertThat(exists(sql, next)).isFalse();
        assertThat(exists(sql, live)).isTrue();
      } finally {
        sql.execute("DROP DATABASE IF EXISTS " + recent);
        sql.execute("DROP DATABASE IF EXISTS " + stale);
      }
      assertThat(exists(sql, live)).isFalse();
    }
  }

  private boolean exists(Statement sql, String name) throws SQLException {
    try (var rows = sql.executeQuery("SHOW DATABASES WHERE `Database` = '" + name + "'")) {
      return rows.next();
    }
  }
}
