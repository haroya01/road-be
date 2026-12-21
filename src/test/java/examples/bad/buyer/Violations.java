package examples.bad.buyer;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.function.Supplier;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class Violations {
  JdbcTemplate template;
  JdbcClient client;

  void query(EntityManager manager) {
    manager.createNativeQuery("select 1");
  }

  @Query(value = "select * from items", nativeQuery = true)
  String nativeSql() {
    return "";
  }

  void readTime() {
    Instant.now();
    LocalDate.now(ZoneOffset.UTC);
    LocalDateTime.now();
    ZonedDateTime.now();
    Clock.systemUTC();
    System.currentTimeMillis();
  }

  Supplier<OffsetDateTime> time = OffsetDateTime::now;
}
