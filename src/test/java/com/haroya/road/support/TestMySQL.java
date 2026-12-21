package com.haroya.road.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.TestcontainersConfiguration;

final class TestMySQL extends MySQLContainer {
  private final boolean reusable;
  private TestDatabase database;

  TestMySQL() {
    super("mysql:8.4");
    reusable =
        reuse(
            System.getenv(), TestcontainersConfiguration.getInstance().environmentSupportsReuse());
    withLabel("com.haroya.road.test", "mysql");
    withCommand(
        "--performance-schema=OFF", "--innodb-buffer-pool-size=32M", "--innodb-doublewrite=OFF");
    withReuse(reusable);
  }

  static boolean reuse(Map<String, String> env, boolean enabled) {
    return enabled && "false".equalsIgnoreCase(env.getOrDefault("CI", "false"));
  }

  @Override
  public synchronized void start() {
    if (database != null) return;
    if (reusable) startShared();
    else super.start();
    try {
      database = TestDatabase.create(this, Instant.now());
      withDatabaseName(database.name());
    } catch (SQLException e) {
      if (!reusable) super.stop();
      throw new IllegalStateException("Cannot create test database", e);
    }
  }

  private void startShared() {
    var path = Path.of(System.getProperty("java.io.tmpdir"), "road-mysql.lock");
    synchronized (TestMySQL.class) {
      try (var file = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
          var lock = file.lock()) {
        super.start();
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }

  @Override
  public synchronized void stop() {
    try {
      if (database != null) database.close();
    } catch (SQLException e) {
      throw new IllegalStateException("Cannot drop test database", e);
    } finally {
      database = null;
      withDatabaseName("test");
      if (!reusable) super.stop();
    }
  }
}
