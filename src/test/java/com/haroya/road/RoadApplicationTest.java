package com.haroya.road;

import static org.assertj.core.api.Assertions.assertThat;

import io.queryaudit.core.contract.QueryContractScope;
import io.queryaudit.core.model.QueryRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;

@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "query-audit.contracts.path=src/test/resources/query-contracts",
      "management.endpoint.health.show-details=always"
    })
class RoadApplicationTest {

  @Container @ServiceConnection static final MySQLContainer mysql = new MySQLContainer("mysql:8.4");

  @Test
  void flywayInitializesMySql(@Autowired JdbcTemplate jdbc, @Autowired QueryContractScope contracts)
      throws Exception {
    try (var connection = jdbc.getDataSource().getConnection()) {
      var metadata = connection.getMetaData();
      assertThat(metadata.getDatabaseProductName()).isEqualTo("MySQL");
      assertThat(metadata.getDatabaseMajorVersion()).isEqualTo(8);
    }
    var sql = "SELECT COUNT(*) FROM flyway_schema_history WHERE success = 0";
    var history = contracts.capture("flyway-history", () -> jdbc.queryForObject(sql, Long.class));
    assertThat(history.value()).isZero();
    assertThat(history.queries()).extracting(QueryRecord::sql).containsExactly(sql);
  }

  @Test
  void healthIsUp(@LocalServerPort int port, @Autowired QueryContractScope contracts)
      throws Exception {
    var client = RestClient.create("http://localhost:" + port);
    var captured =
        contracts.capture(
            "actuator-health",
            () -> client.get().uri("/actuator/health").retrieve().toEntity(JsonNode.class));

    assertThat(captured.value().getStatusCode()).isEqualTo(HttpStatus.OK);
    var health = captured.value().getBody();
    assertThat(health.path("status").asString()).isEqualTo("UP");
    assertThat(health.at("/components/db/status").asString()).isEqualTo("UP");
    assertThat(health.at("/components/db/details/validationQuery").asString())
        .isEqualTo("isValid()");
    contracts.verify(captured);
    assertThat(captured.queries()).isEmpty();
  }
}
