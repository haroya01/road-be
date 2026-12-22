package com.haroya.road.common.logging;

import java.sql.SQLException;
import java.util.Map;
import java.util.Set;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.internal.exception.FlywayMigrateException;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.web.server.PortInUseException;
import org.springframework.validation.FieldError;

record StartupFailure(String reason, String detail) {
  private static final Map<String, String> SETTINGS =
      Map.ofEntries(
          Map.entry("MARK_PEPPER is required", "MARK_PEPPER"),
          Map.entry("Required key 'MARK_PEPPER' not found", "MARK_PEPPER"),
          Map.entry("Invalid Apple configuration", "APPLE_BUNDLE_ID"),
          Map.entry("Missing API host", "ROAD_API_HOST"),
          Map.entry("Missing admin host", "ROAD_ADMIN_HOST"),
          Map.entry("Invalid internal port", "ROAD_ADMIN_INTERNAL_PORT"),
          Map.entry("APP_ATTEST_APP_ID", "APP_ATTEST_APP_ID"),
          Map.entry("APP_ATTEST_ENVIRONMENT", "APP_ATTEST_ENVIRONMENT"),
          Map.entry("note.image-url-ttl", "CARD_IMAGE_URL_TTL"),
          Map.entry("photos.bucket", "S3_BUCKET"),
          Map.entry("photos.region", "S3_REGION"));
  private static final Set<String> OTHER =
      Set.of(
          "java.lang.LinkageError",
          "java.net.BindException",
          "java.lang.OutOfMemoryError",
          "java.lang.NoClassDefFoundError",
          "java.lang.UnsupportedOperationException",
          "java.lang.ExceptionInInitializerError",
          "org.springframework.beans.factory.BeanCreationException",
          "org.springframework.beans.factory.UnsatisfiedDependencyException",
          "org.hibernate.tool.schema.spi.SchemaManagementException");

  static boolean valid(Map<String, Object> fields) {
    if (fields.size() != 4
        || !(fields.get("reason") instanceof String reason)
        || !(fields.get("detail") instanceof String detail)) return false;
    return switch (reason) {
      case "configuration" -> SETTINGS.containsValue(detail);
      case "db_connection", "port_in_use" -> detail.equals("none");
      case "migration" -> detail.equals("unknown") || detail.matches("V[0-9]{1,9}");
      case "exception" ->
          detail.equals("other") || OTHER.contains(detail) || LogFields.EXCEPTIONS.contains(detail);
      default -> false;
    };
  }

  static StartupFailure classify(Throwable failure) {
    Throwable last = failure;
    boolean flyway = false;
    for (int depth = 0; failure != null && depth < 64; depth++, failure = failure.getCause()) {
      last = failure;
      if (failure instanceof PortInUseException) return new StartupFailure("port_in_use", "none");
      if (failure instanceof FlywayMigrateException migrate && migrate.getMigration() != null) {
        var version = migrate.getMigration().getVersion();
        if (version != null && version.toString().matches("[0-9]{1,9}"))
          return new StartupFailure("migration", "V" + version);
      }
      if (failure instanceof FlywayException) flyway = true;
      if (failure instanceof SQLException sql
          && (sql instanceof java.sql.SQLTransientConnectionException
              || sql instanceof java.sql.SQLNonTransientConnectionException
              || (sql.getSQLState() != null && sql.getSQLState().matches("(08|28).*"))))
        return new StartupFailure("db_connection", "none");
      if (failure instanceof BindValidationException bind) {
        var errors = bind.getValidationErrors();
        for (var error : errors.getAllErrors()) {
          if (error instanceof FieldError field) {
            String setting = SETTINGS.get(errors.getName() + "." + field.getField());
            if (setting != null) return new StartupFailure("configuration", setting);
          }
        }
      }
      if (failure instanceof IllegalArgumentException || failure instanceof IllegalStateException) {
        String setting = SETTINGS.get(String.valueOf(failure.getMessage()));
        if (setting != null) return new StartupFailure("configuration", setting);
      }
    }
    if (flyway) return new StartupFailure("migration", "unknown");
    String type = last.getClass().getName();
    return new StartupFailure(
        "exception", OTHER.contains(type) || LogFields.EXCEPTIONS.contains(type) ? type : "other");
  }
}
